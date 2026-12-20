//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/src/codec.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   编解码版本化 manifest envelope 与不可变 contents 块，并以固定 zstd 参数分块确定性压缩状态字节。
//!
//! 边界与不变量：
//!   manifest 固定承载 schema、coreBuildId、payload/compressed 长度、分块声明与状态 SHA-256；
//!   每个 content 块绑定块序号并以其完整物理字节 SHA-256 寻址，version 1 的压缩参数固定；
//!   `SnapshotLimits` 是调用方资源配置，默认只约束单块与 manifest 占用，不按业务状态总量拒绝。
//!
//! 失败与恢复：
//!   未知版本、截断、尾随数据、坏校验和、重复块、缺块、越界声明和压缩炸弹均稳定分类；
//!   流式读取失败或目标写入失败返回独立错误，已写入部分由上层按自己的事务边界处理。
//!
//! 已知风险：
//!   确定性依赖固定版本 zstd 与固定参数；升级压缩实现时必须保留 version 1 解码身份或显式换版本。
//!
//! 最近修改：2026-12-19 22:18:27 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::{SnapshotError, SnapshotErrorKind};
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::io::{self, Read};

/// 当前 manifest 与 content 块支持的快照 schema 版本。
pub const SNAPSHOT_SCHEMA_VERSION: u32 = 1;
/// 默认状态分块字节数。
pub const DEFAULT_CHUNK_SIZE: u32 = 262_144;
/// version 1 固定使用的 zstd 压缩等级。
pub const ZSTD_COMPRESSION_LEVEL: i32 = 3;
/// 唯一 manifest 物理 key。
pub const MANIFEST_KEY: &str = "sector_bourse.snapshot.vnext.manifest";
/// 不可变 contents 块物理 key 前缀。
pub const CONTENT_KEY_PREFIX: &str = "sector_bourse.snapshot.vnext.content.";

const MANIFEST_MAGIC: &[u8; 8] = b"SXBSNPM1";
const CONTENT_MAGIC: &[u8; 8] = b"SXBVBLK1";
const ZSTD_CODEC_ID: u8 = 1;
const ZSTD_LEVEL_WIRE: u8 = 3;
const MANIFEST_FLAGS_ZERO: u32 = 0;
const MANIFEST_FIXED_HEADER_LEN: usize = 76;
const CHUNK_DESCRIPTOR_LEN: usize = 44;
const CHECKSUM_LEN: usize = 32;
const CONTENT_HEADER_LEN_U32: u32 = 24;
pub(crate) const CONTENT_HEADER_LEN: usize = 24;

#[cfg(test)]
const OFF_SCHEMA_VERSION: usize = 8;
#[cfg(test)]
const OFF_PAYLOAD_LEN: usize = 20;
#[cfg(test)]
const OFF_CHUNK_COUNT: usize = 40;

/// 调用方配置的编解码与恢复资源上限，不是业务状态总量语义。
///
/// 默认不限制 payload、压缩载荷总量或块数量；实际内存仍受块大小、编码块大小、
/// manifest 大小和 `coreBuildId` 长度等可配置资源上限约束。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SnapshotLimits {
    max_payload_bytes: Option<u64>,
    max_compressed_payload_bytes: Option<u64>,
    max_chunk_size: u32,
    max_chunk_count: Option<u32>,
    max_encoded_block_bytes: u32,
    max_manifest_bytes: usize,
    max_core_build_id_bytes: usize,
}

impl Default for SnapshotLimits {
    fn default() -> Self {
        Self {
            max_payload_bytes: None,
            max_compressed_payload_bytes: None,
            max_chunk_size: 16_777_216,
            max_chunk_count: None,
            max_encoded_block_bytes: 18_874_368,
            max_manifest_bytes: 8_388_608,
            max_core_build_id_bytes: 128,
        }
    }
}

impl SnapshotLimits {
    /// 返回最大未压缩状态字节数的兼容表示。
    ///
    /// 返回 `u64::MAX` 表示未配置更紧的总量上限；需要区别“未配置”时使用 [`Self::payload_limit`]。
    #[must_use]
    pub const fn max_payload_bytes(self) -> u64 {
        match self.max_payload_bytes {
            Some(value) => value,
            None => u64::MAX,
        }
    }

    /// 返回调用方配置的未压缩总字节上限；`None` 表示不按状态总量拒绝。
    #[must_use]
    pub const fn payload_limit(self) -> Option<u64> {
        self.max_payload_bytes
    }

    /// 返回最大压缩载荷字节数的兼容表示。
    ///
    /// 返回 `u64::MAX` 表示未配置更紧的总量上限；需要区别“未配置”时使用
    /// [`Self::compressed_payload_limit`]。
    #[must_use]
    pub const fn max_compressed_payload_bytes(self) -> u64 {
        match self.max_compressed_payload_bytes {
            Some(value) => value,
            None => u64::MAX,
        }
    }

    /// 返回调用方配置的压缩载荷总量上限；`None` 表示不按压缩总量拒绝。
    #[must_use]
    pub const fn compressed_payload_limit(self) -> Option<u64> {
        self.max_compressed_payload_bytes
    }

    /// 返回单个块允许的最大未压缩字节数。
    #[must_use]
    pub const fn max_chunk_size(self) -> u32 {
        self.max_chunk_size
    }

    /// 返回最大块数量的兼容表示。
    ///
    /// 返回 `u32::MAX` 表示未配置更紧的数量上限；需要区别“未配置”时使用
    /// [`Self::chunk_count_limit`]。
    #[must_use]
    pub const fn max_chunk_count(self) -> u32 {
        match self.max_chunk_count {
            Some(value) => value,
            None => u32::MAX,
        }
    }

    /// 返回调用方配置的块数量上限；`None` 表示不配置更紧的数量上限。
    #[must_use]
    pub const fn chunk_count_limit(self) -> Option<u32> {
        self.max_chunk_count
    }

    /// 返回单个物理 content 块的最大字节数。
    #[must_use]
    pub const fn max_encoded_block_bytes(self) -> u32 {
        self.max_encoded_block_bytes
    }

    /// 返回 manifest 最大字节数。
    #[must_use]
    pub const fn max_manifest_bytes(self) -> usize {
        self.max_manifest_bytes
    }

    /// 返回 `coreBuildId` 最大字节数。
    #[must_use]
    pub const fn max_core_build_id_bytes(self) -> usize {
        self.max_core_build_id_bytes
    }

    /// 替换最大未压缩状态字节数。
    #[must_use]
    pub const fn with_max_payload_bytes(mut self, value: u64) -> Self {
        self.max_payload_bytes = if value == u64::MAX { None } else { Some(value) };
        self
    }

    /// 移除未压缩状态总量上限。
    #[must_use]
    pub const fn without_payload_limit(mut self) -> Self {
        self.max_payload_bytes = None;
        self
    }

    /// 替换最大压缩载荷字节数。
    #[must_use]
    pub const fn with_max_compressed_payload_bytes(mut self, value: u64) -> Self {
        self.max_compressed_payload_bytes = if value == u64::MAX { None } else { Some(value) };
        self
    }

    /// 移除压缩载荷总量上限。
    #[must_use]
    pub const fn without_compressed_payload_limit(mut self) -> Self {
        self.max_compressed_payload_bytes = None;
        self
    }

    /// 替换单个块允许的最大未压缩字节数。
    #[must_use]
    pub const fn with_max_chunk_size(mut self, value: u32) -> Self {
        self.max_chunk_size = value;
        self
    }

    /// 替换最大块数量。
    #[must_use]
    pub const fn with_max_chunk_count(mut self, value: u32) -> Self {
        self.max_chunk_count = if value == u32::MAX { None } else { Some(value) };
        self
    }

    /// 移除块数量上限。
    #[must_use]
    pub const fn without_chunk_count_limit(mut self) -> Self {
        self.max_chunk_count = None;
        self
    }

    /// 替换单个物理 content 块的最大字节数。
    #[must_use]
    pub const fn with_max_encoded_block_bytes(mut self, value: u32) -> Self {
        self.max_encoded_block_bytes = value;
        self
    }

    /// 替换 manifest 最大字节数。
    #[must_use]
    pub const fn with_max_manifest_bytes(mut self, value: usize) -> Self {
        self.max_manifest_bytes = value;
        self
    }

    /// 替换 `coreBuildId` 最大字节数。
    #[must_use]
    pub const fn with_max_core_build_id_bytes(mut self, value: usize) -> Self {
        self.max_core_build_id_bytes = value;
        self
    }

    /// 同时移除 payload、压缩载荷和块数量的总量上限。
    ///
    /// 单块、编码块、manifest 和 `coreBuildId` 的资源配置仍然生效。
    #[must_use]
    pub const fn without_total_limits(mut self) -> Self {
        self.max_payload_bytes = None;
        self.max_compressed_payload_bytes = None;
        self.max_chunk_count = None;
        self
    }
}

/// 一次确定性快照编码选项。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SnapshotOptions {
    chunk_size: u32,
    limits: SnapshotLimits,
}

impl Default for SnapshotOptions {
    fn default() -> Self {
        Self {
            chunk_size: DEFAULT_CHUNK_SIZE,
            limits: SnapshotLimits::default(),
        }
    }
}

impl SnapshotOptions {
    /// 使用指定未压缩块大小和默认资源配置创建选项。
    #[must_use]
    pub fn new(chunk_size: u32) -> Self {
        Self {
            chunk_size,
            limits: SnapshotLimits::default(),
        }
    }

    /// 替换编码与 manifest 资源配置。
    #[must_use]
    pub const fn with_limits(mut self, limits: SnapshotLimits) -> Self {
        self.limits = limits;
        self
    }

    /// 返回未压缩块大小。
    #[must_use]
    pub const fn chunk_size(self) -> u32 {
        self.chunk_size
    }

    /// 返回编码使用的资源配置。
    #[must_use]
    pub const fn limits(self) -> SnapshotLimits {
        self.limits
    }
}

/// 流式编码的原始 blocks 与 manifest 输出目标。
///
/// 编码器按块序号调用 [`Self::write_content_block`]，全部块成功后再调用一次
/// [`Self::write_manifest`]。该端口不做回滚或稳定回读；需要发布事务语义时使用
/// `SnapshotRepository::publish_from_reader`。
pub trait SnapshotStreamSink {
    /// 写出一个完整物理 content 块。
    ///
    /// 返回诊断文本表示目标拒绝本次写入。
    fn write_content_block(&mut self, key: &str, bytes: &[u8]) -> Result<(), String>;

    /// 写出确定性 manifest envelope 字节。
    ///
    /// 返回诊断文本表示目标拒绝本次写入。
    fn write_manifest(&mut self, bytes: &[u8]) -> Result<(), String>;
}

/// manifest 中一个不可变 contents 块描述符。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ChunkDescriptor {
    index: u32,
    raw_len: u32,
    encoded_len: u32,
    sha256: [u8; 32],
}

impl ChunkDescriptor {
    /// 返回从零开始的块序号。
    #[must_use]
    pub const fn index(&self) -> u32 {
        self.index
    }

    /// 返回块解压后的精确字节数。
    #[must_use]
    pub const fn raw_len(&self) -> u32 {
        self.raw_len
    }

    /// 返回完整物理 content 块字节数。
    #[must_use]
    pub const fn encoded_len(&self) -> u32 {
        self.encoded_len
    }

    /// 返回完整物理 content 块的原始 SHA-256。
    #[must_use]
    pub const fn sha256(&self) -> [u8; 32] {
        self.sha256
    }

    /// 返回完整物理 content 块的小写十六进制 SHA-256。
    #[must_use]
    pub fn sha256_hex(&self) -> String {
        lower_hex(&self.sha256)
    }

    /// 返回该块唯一的物理 key。
    #[must_use]
    pub fn content_key(&self) -> String {
        format!("{CONTENT_KEY_PREFIX}{}", self.sha256_hex())
    }

    const fn compressed_len(&self) -> u32 {
        self.encoded_len.saturating_sub(CONTENT_HEADER_LEN_U32)
    }
}

/// 唯一 manifest 承载的版本化快照 envelope。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SnapshotManifest {
    core_build_id: String,
    payload_len: u64,
    compressed_payload_len: u64,
    chunk_size: u32,
    state_sha256: [u8; 32],
    chunks: Vec<ChunkDescriptor>,
}

impl SnapshotManifest {
    /// 返回 envelope schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        SNAPSHOT_SCHEMA_VERSION
    }

    /// 返回生成该快照的 Rust 核心 build 标识。
    #[must_use]
    pub fn core_build_id(&self) -> &str {
        &self.core_build_id
    }

    /// 返回未压缩状态载荷字节数。
    #[must_use]
    pub const fn payload_len(&self) -> u64 {
        self.payload_len
    }

    /// 返回全部块中 zstd 压缩载荷的累计字节数。
    #[must_use]
    pub const fn compressed_payload_len(&self) -> u64 {
        self.compressed_payload_len
    }

    /// 返回编码时的未压缩块大小。
    #[must_use]
    pub const fn chunk_size(&self) -> u32 {
        self.chunk_size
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

    /// 返回有序分块描述符。
    #[must_use]
    pub fn chunks(&self) -> &[ChunkDescriptor] {
        &self.chunks
    }

    /// 返回块数量。
    #[must_use]
    pub fn chunk_count(&self) -> usize {
        self.chunks.len()
    }

    /// 按当前 schema 确定性编码 manifest envelope。
    pub fn encode(&self) -> Result<Vec<u8>, SnapshotError> {
        encode_manifest_bytes(self)
    }

    /// 使用默认资源上限严格解码 manifest envelope。
    pub fn decode(bytes: &[u8]) -> Result<Self, SnapshotError> {
        Self::decode_with_limits(bytes, SnapshotLimits::default())
    }

    /// 使用调用方资源上限严格解码 manifest envelope。
    pub fn decode_with_limits(bytes: &[u8], limits: SnapshotLimits) -> Result<Self, SnapshotError> {
        decode_manifest_with_limits(bytes, limits)
    }
}

/// 待写入的不可变 contents 块。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EncodedContentBlock {
    key: String,
    bytes: Vec<u8>,
    descriptor: ChunkDescriptor,
}

impl EncodedContentBlock {
    /// 返回内容寻址物理 key。
    #[must_use]
    pub fn key(&self) -> &str {
        &self.key
    }

    /// 返回应原样写入的物理块字节。
    #[must_use]
    pub fn bytes(&self) -> &[u8] {
        &self.bytes
    }

    /// 返回 manifest 中的块描述符。
    #[must_use]
    pub const fn descriptor(&self) -> &ChunkDescriptor {
        &self.descriptor
    }
}

/// 一次完整的内存编码结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EncodedSnapshot {
    manifest: SnapshotManifest,
    manifest_bytes: Vec<u8>,
    blocks: Vec<EncodedContentBlock>,
}

impl EncodedSnapshot {
    /// 返回版本化 envelope。
    #[must_use]
    pub const fn manifest(&self) -> &SnapshotManifest {
        &self.manifest
    }

    /// 返回确定性 manifest 物理字节。
    #[must_use]
    pub fn manifest_bytes(&self) -> &[u8] {
        &self.manifest_bytes
    }

    /// 返回有序不可变 contents 块。
    #[must_use]
    pub fn blocks(&self) -> &[EncodedContentBlock] {
        &self.blocks
    }
}

/// 将状态字节确定性编码为版本化 manifest 与不可变 contents 块。
pub fn encode_snapshot(
    core_build_id: &str,
    payload: &[u8],
    options: SnapshotOptions,
) -> Result<EncodedSnapshot, SnapshotError> {
    let mut blocks = Vec::new();
    let mut reader = payload;
    let encoded = encode_snapshot_with(core_build_id, &mut reader, options, |block| {
        blocks.push(block);
        Ok(())
    })?;
    Ok(EncodedSnapshot {
        manifest: encoded.manifest,
        manifest_bytes: encoded.manifest_bytes,
        blocks,
    })
}

/// 从 `Read` 分块读取状态并编码为版本化 manifest 与不可变 contents 块。
///
/// 该入口不再同时持有完整原始 payload 与完整编码结果，只在内存中保留单块工作缓冲、
/// 块描述符和最终编码块；总内存仍随输出块集合增长。需要只保留单块与 manifest
/// 时使用 [`encode_snapshot_stream`] 或 `SnapshotRepository::publish_from_reader`。
///
/// # 错误
///
/// 来源读取失败返回 [`SnapshotErrorKind::SourceReadFailed`]；资源配置、压缩和协议校验
/// 错误与 [`encode_snapshot`] 保持一致。
pub fn encode_snapshot_from_reader<R>(
    core_build_id: &str,
    mut reader: R,
    options: SnapshotOptions,
) -> Result<EncodedSnapshot, SnapshotError>
where
    R: Read,
{
    let mut blocks = Vec::new();
    let encoded = encode_snapshot_with(core_build_id, &mut reader, options, |block| {
        blocks.push(block);
        Ok(())
    })?;
    Ok(EncodedSnapshot {
        manifest: encoded.manifest,
        manifest_bytes: encoded.manifest_bytes,
        blocks,
    })
}

/// 从 `Read` 分块读取状态并逐块写出 blocks，全部成功后写出 manifest。
///
/// key、块哈希、manifest 字节和压缩参数与 [`encode_snapshot`] 完全一致。编码器只保留
/// 单块输入缓冲、当前压缩块与块描述符；输出目标负责处理部分写入后的清理或重试。
///
/// # 错误
///
/// 来源读取失败返回 [`SnapshotErrorKind::SourceReadFailed`]；目标拒绝块或 manifest
/// 写入返回 [`SnapshotErrorKind::TargetWriteFailed`]。
pub fn encode_snapshot_stream<R, S>(
    core_build_id: &str,
    mut reader: R,
    options: SnapshotOptions,
    sink: &mut S,
) -> Result<SnapshotManifest, SnapshotError>
where
    R: Read,
    S: SnapshotStreamSink + ?Sized,
{
    let encoded = encode_snapshot_with(core_build_id, &mut reader, options, |block| {
        sink.write_content_block(block.key(), block.bytes())
            .map_err(|diagnostic| {
                error(
                    SnapshotErrorKind::TargetWriteFailed,
                    format!(
                        "failed to write stream content block {}: {diagnostic}",
                        block.key()
                    ),
                )
            })
    })?;
    sink.write_manifest(&encoded.manifest_bytes)
        .map_err(|diagnostic| {
            error(
                SnapshotErrorKind::TargetWriteFailed,
                format!("failed to write stream manifest: {diagnostic}"),
            )
        })?;
    Ok(encoded.manifest)
}

pub(crate) struct EncodedManifestParts {
    pub(crate) manifest: SnapshotManifest,
    pub(crate) manifest_bytes: Vec<u8>,
}

pub(crate) fn encode_snapshot_with<R, F>(
    core_build_id: &str,
    reader: &mut R,
    options: SnapshotOptions,
    mut on_block: F,
) -> Result<EncodedManifestParts, SnapshotError>
where
    R: Read + ?Sized,
    F: FnMut(EncodedContentBlock) -> Result<(), SnapshotError>,
{
    validate_encode_options(core_build_id, options)?;
    let limits = options.limits;
    let chunk_size = options.chunk_size;
    let chunk_size_usize = usize::try_from(chunk_size).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "chunk size does not fit usize",
        )
    })?;
    let mut read_buffer = vec![0_u8; chunk_size_usize];
    let mut descriptors = Vec::new();
    let mut state_hasher = Sha256::new();
    let mut payload_len = 0_u64;
    let mut compressed_payload_len = 0_u64;

    loop {
        let raw_len = read_chunk(reader, &mut read_buffer)?;
        if raw_len == 0 {
            break;
        }

        let raw_len_u64 = u64::try_from(raw_len).map_err(|_| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "chunk raw length does not fit u64",
            )
        })?;
        let next_payload_len = payload_len.checked_add(raw_len_u64).ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "payload length overflows u64",
            )
        })?;
        if let Some(max_payload_bytes) = limits.max_payload_bytes {
            if next_payload_len > max_payload_bytes {
                return Err(error(
                    SnapshotErrorKind::LimitExceeded,
                    "payload length exceeds configured maximum",
                ));
            }
        }

        let next_chunk_count = u64::try_from(descriptors.len())
            .map_err(|_| {
                error(
                    SnapshotErrorKind::LimitExceeded,
                    "chunk count does not fit u64",
                )
            })?
            .checked_add(1)
            .ok_or_else(|| {
                error(
                    SnapshotErrorKind::LimitExceeded,
                    "chunk count overflows u64",
                )
            })?;
        if let Some(max_chunk_count) = limits.max_chunk_count {
            if next_chunk_count > u64::from(max_chunk_count) {
                return Err(error(
                    SnapshotErrorKind::LimitExceeded,
                    "chunk count exceeds configured maximum",
                ));
            }
        }
        if next_chunk_count > u64::from(u32::MAX) {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "chunk count exceeds u32 protocol capacity",
            ));
        }
        let next_chunk_count_usize = descriptors.len().checked_add(1).ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "chunk count overflows usize",
            )
        })?;
        if manifest_encoded_len(core_build_id.len(), next_chunk_count_usize)?
            > limits.max_manifest_bytes
        {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "encoded manifest exceeds configured maximum",
            ));
        }
        let index = u32::try_from(descriptors.len()).map_err(|_| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "chunk index does not fit u32",
            )
        })?;
        let raw_chunk = read_buffer.get(..raw_len).ok_or_else(|| {
            error(
                SnapshotErrorKind::SourceReadFailed,
                "reader produced a chunk longer than its buffer",
            )
        })?;
        let block = encode_content_block(index, raw_chunk, limits)?;
        compressed_payload_len = compressed_payload_len
            .checked_add(u64::from(block.descriptor.compressed_len()))
            .ok_or_else(|| {
                error(
                    SnapshotErrorKind::LimitExceeded,
                    "compressed payload length overflows u64",
                )
            })?;
        if let Some(max_compressed_payload_bytes) = limits.max_compressed_payload_bytes {
            if compressed_payload_len > max_compressed_payload_bytes {
                return Err(error(
                    SnapshotErrorKind::LimitExceeded,
                    "compressed payload exceeds configured maximum",
                ));
            }
        }

        state_hasher.update(raw_chunk);
        payload_len = next_payload_len;
        let descriptor = block.descriptor.clone();
        on_block(block)?;
        descriptors.push(descriptor);
    }

    let chunk_count = u32::try_from(descriptors.len()).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "chunk count does not fit u32",
        )
    })?;
    let expected_chunks = if payload_len == 0 {
        0
    } else {
        payload_len.div_ceil(u64::from(chunk_size))
    };
    if u64::from(chunk_count) != expected_chunks {
        return Err(error(
            SnapshotErrorKind::InvalidDeclaration,
            "encoded chunk count differs from declared payload",
        ));
    }

    let manifest = SnapshotManifest {
        core_build_id: core_build_id.to_owned(),
        payload_len,
        compressed_payload_len,
        chunk_size,
        state_sha256: state_hasher.finalize().into(),
        chunks: descriptors,
    };
    let manifest_bytes = encode_manifest_bytes(&manifest)?;
    if manifest_bytes.len() > limits.max_manifest_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "encoded manifest exceeds configured maximum",
        ));
    }

    Ok(EncodedManifestParts {
        manifest,
        manifest_bytes,
    })
}

pub(crate) fn validate_encode_options(
    core_build_id: &str,
    options: SnapshotOptions,
) -> Result<(), SnapshotError> {
    let limits = options.limits;
    validate_limits(limits)?;
    validate_core_build_id(core_build_id, &limits)?;

    if options.chunk_size == 0 {
        return Err(error(
            SnapshotErrorKind::InvalidLimits,
            "chunk_size must be greater than zero",
        ));
    }
    if options.chunk_size > limits.max_chunk_size {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "chunk_size exceeds configured maximum",
        ));
    }
    if manifest_encoded_len(core_build_id.len(), 0)? > limits.max_manifest_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "encoded manifest exceeds configured maximum",
        ));
    }
    Ok(())
}

fn encode_content_block(
    index: u32,
    raw_chunk: &[u8],
    limits: SnapshotLimits,
) -> Result<EncodedContentBlock, SnapshotError> {
    let raw_len = u32::try_from(raw_chunk.len()).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "raw chunk length does not fit u32",
        )
    })?;
    let compressed =
        zstd::bulk::compress(raw_chunk, ZSTD_COMPRESSION_LEVEL).map_err(|failure| {
            error(
                SnapshotErrorKind::CompressionFailed,
                format!("zstd compression failed: {failure}"),
            )
        })?;
    let compressed_len = u32::try_from(compressed.len()).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "compressed chunk length does not fit u32",
        )
    })?;
    let compressed_len_usize = usize::try_from(compressed_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "compressed chunk length does not fit usize",
        )
    })?;
    let encoded_capacity = CONTENT_HEADER_LEN
        .checked_add(compressed_len_usize)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "encoded block length overflows usize",
            )
        })?;
    let encoded_len = u32::try_from(encoded_capacity).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "encoded block length does not fit u32",
        )
    })?;
    if encoded_len > limits.max_encoded_block_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "encoded block exceeds configured maximum",
        ));
    }

    let mut block_bytes = Vec::with_capacity(encoded_capacity);
    block_bytes.extend_from_slice(CONTENT_MAGIC);
    block_bytes.extend_from_slice(&SNAPSHOT_SCHEMA_VERSION.to_be_bytes());
    block_bytes.extend_from_slice(&index.to_be_bytes());
    block_bytes.extend_from_slice(&raw_len.to_be_bytes());
    block_bytes.extend_from_slice(&compressed_len.to_be_bytes());
    block_bytes.extend_from_slice(&compressed);

    let digest: [u8; 32] = Sha256::digest(&block_bytes).into();
    let descriptor = ChunkDescriptor {
        index,
        raw_len,
        encoded_len,
        sha256: digest,
    };
    let key = descriptor.content_key();
    Ok(EncodedContentBlock {
        key,
        bytes: block_bytes,
        descriptor,
    })
}

pub(crate) fn read_chunk<R>(reader: &mut R, buffer: &mut [u8]) -> Result<usize, SnapshotError>
where
    R: Read + ?Sized,
{
    let mut filled = 0_usize;
    while filled < buffer.len() {
        let remaining = buffer.get_mut(filled..).ok_or_else(|| {
            error(
                SnapshotErrorKind::SourceReadFailed,
                "read buffer offset exceeds configured chunk size",
            )
        })?;
        match reader.read(remaining) {
            Ok(0) => break,
            Ok(read) => {
                if read > remaining.len() {
                    return Err(error(
                        SnapshotErrorKind::SourceReadFailed,
                        "reader reported more bytes than the provided buffer",
                    ));
                }
                filled = filled.checked_add(read).ok_or_else(|| {
                    error(
                        SnapshotErrorKind::SourceReadFailed,
                        "read offset overflows usize",
                    )
                })?;
            }
            Err(failure) if failure.kind() == io::ErrorKind::Interrupted => {}
            Err(failure) => {
                return Err(error(
                    SnapshotErrorKind::SourceReadFailed,
                    format!("snapshot source read failed: {failure}"),
                ));
            }
        }
    }
    Ok(filled)
}

pub(crate) fn decode_manifest_with_limits(
    bytes: &[u8],
    limits: SnapshotLimits,
) -> Result<SnapshotManifest, SnapshotError> {
    validate_limits(limits)?;
    if bytes.len() > limits.max_manifest_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "manifest length exceeds configured maximum",
        ));
    }

    let minimum_len = MANIFEST_FIXED_HEADER_LEN
        .checked_add(CHECKSUM_LEN)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::InvalidManifest,
                "manifest minimum overflow",
            )
        })?;
    if bytes.len() < minimum_len {
        return Err(error(
            SnapshotErrorKind::Truncated,
            "manifest is shorter than fixed header and checksum",
        ));
    }

    let mut cursor = ByteCursor::new(bytes);
    let magic = cursor.read_array::<8>()?;
    if &magic != MANIFEST_MAGIC {
        return Err(error(
            SnapshotErrorKind::InvalidManifest,
            "manifest magic is invalid",
        ));
    }
    let schema_version = cursor.read_u32()?;
    if schema_version != SNAPSHOT_SCHEMA_VERSION {
        return Err(error(
            SnapshotErrorKind::UnsupportedVersion,
            format!("unsupported snapshot schema version {schema_version}"),
        ));
    }
    let flags = cursor.read_u32()?;
    if flags != MANIFEST_FLAGS_ZERO {
        return Err(error(
            SnapshotErrorKind::InvalidManifest,
            "manifest flags must be zero",
        ));
    }
    let core_build_id_len = usize::from(cursor.read_u16()?);
    let codec_id = cursor.read_u8()?;
    if codec_id != ZSTD_CODEC_ID {
        return Err(error(
            SnapshotErrorKind::UnsupportedCompression,
            format!("unsupported compression codec {codec_id}"),
        ));
    }
    let compression_level = cursor.read_i8()?;
    if i32::from(compression_level) != ZSTD_COMPRESSION_LEVEL {
        return Err(error(
            SnapshotErrorKind::UnsupportedCompression,
            format!("unsupported zstd level {compression_level}"),
        ));
    }
    let payload_len = cursor.read_u64()?;
    let compressed_payload_len = cursor.read_u64()?;
    let chunk_size = cursor.read_u32()?;
    let chunk_count = cursor.read_u32()?;
    let state_sha256 = cursor.read_array::<32>()?;

    if core_build_id_len == 0 {
        return Err(error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId must not be empty",
        ));
    }
    if core_build_id_len > limits.max_core_build_id_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "coreBuildId length exceeds configured maximum",
        ));
    }
    if let Some(max_payload_bytes) = limits.max_payload_bytes {
        if payload_len > max_payload_bytes {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "declared payload length exceeds configured maximum",
            ));
        }
    }
    if let Some(max_compressed_payload_bytes) = limits.max_compressed_payload_bytes {
        if compressed_payload_len > max_compressed_payload_bytes {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "declared compressed payload length exceeds configured maximum",
            ));
        }
    }
    if chunk_size == 0 {
        return Err(error(
            SnapshotErrorKind::InvalidDeclaration,
            "declared chunk size must be greater than zero",
        ));
    }
    if chunk_size > limits.max_chunk_size {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "declared chunk size exceeds configured maximum",
        ));
    }
    if let Some(max_chunk_count) = limits.max_chunk_count {
        if chunk_count > max_chunk_count {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "declared chunk count exceeds configured maximum",
            ));
        }
    }

    let expected_chunks = if payload_len == 0 {
        0
    } else {
        payload_len.div_ceil(u64::from(chunk_size))
    };
    if u64::from(chunk_count) != expected_chunks {
        return Err(error(
            SnapshotErrorKind::InvalidDeclaration,
            "declared chunk count does not match payload length and chunk size",
        ));
    }

    let chunk_count_usize = usize::try_from(chunk_count).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "declared chunk count does not fit usize",
        )
    })?;
    let descriptor_bytes = chunk_count_usize
        .checked_mul(CHUNK_DESCRIPTOR_LEN)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "descriptor bytes overflow usize",
            )
        })?;
    let expected_len = MANIFEST_FIXED_HEADER_LEN
        .checked_add(core_build_id_len)
        .and_then(|value| value.checked_add(descriptor_bytes))
        .and_then(|value| value.checked_add(CHECKSUM_LEN))
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "manifest length overflows usize",
            )
        })?;
    if bytes.len() < expected_len {
        return Err(error(
            SnapshotErrorKind::Truncated,
            "manifest is shorter than declared envelope",
        ));
    }
    if bytes.len() > expected_len {
        return Err(error(
            SnapshotErrorKind::TrailingBytes,
            "manifest contains bytes after declared envelope",
        ));
    }

    let checksum_offset = expected_len.checked_sub(CHECKSUM_LEN).ok_or_else(|| {
        error(
            SnapshotErrorKind::InvalidManifest,
            "manifest checksum offset underflow",
        )
    })?;
    let body = bytes
        .get(..checksum_offset)
        .ok_or_else(|| error(SnapshotErrorKind::Truncated, "manifest body is missing"))?;
    let encoded_checksum = bytes
        .get(checksum_offset..)
        .ok_or_else(|| error(SnapshotErrorKind::Truncated, "manifest checksum is missing"))?;
    let computed_checksum = Sha256::digest(body);
    if encoded_checksum != computed_checksum.as_slice() {
        return Err(error(
            SnapshotErrorKind::ManifestHashMismatch,
            "manifest checksum does not match envelope bytes",
        ));
    }

    let core_build_id_bytes = cursor.read_exact(core_build_id_len)?;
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

    let mut chunks = Vec::with_capacity(chunk_count_usize);
    let mut seen_indexes = BTreeSet::new();
    let mut seen_hashes = BTreeSet::new();
    let mut consumed_raw = 0_u64;
    let mut summed_compressed = 0_u64;

    for ordinal in 0..chunk_count_usize {
        let descriptor_index = cursor.read_u32()?;
        let raw_len = cursor.read_u32()?;
        let encoded_len = cursor.read_u32()?;
        let sha256 = cursor.read_array::<32>()?;

        if !seen_indexes.insert(descriptor_index) || !seen_hashes.insert(sha256) {
            return Err(error(
                SnapshotErrorKind::DuplicateChunk,
                format!("duplicate chunk declaration at ordinal {ordinal}"),
            ));
        }
        let expected_index = u32::try_from(ordinal).map_err(|_| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "descriptor ordinal does not fit u32",
            )
        })?;
        if descriptor_index != expected_index {
            return Err(error(
                SnapshotErrorKind::InvalidDeclaration,
                "chunk index is not contiguous from zero",
            ));
        }

        let remaining = payload_len.checked_sub(consumed_raw).ok_or_else(|| {
            error(
                SnapshotErrorKind::InvalidDeclaration,
                "chunk raw lengths exceed payload length",
            )
        })?;
        let expected_raw = u32::try_from(remaining.min(u64::from(chunk_size))).map_err(|_| {
            error(
                SnapshotErrorKind::InvalidDeclaration,
                "expected chunk raw length does not fit u32",
            )
        })?;
        if raw_len != expected_raw {
            return Err(error(
                SnapshotErrorKind::InvalidDeclaration,
                "chunk raw length does not match deterministic chunking",
            ));
        }
        consumed_raw = consumed_raw
            .checked_add(u64::from(raw_len))
            .ok_or_else(|| {
                error(
                    SnapshotErrorKind::InvalidDeclaration,
                    "chunk raw length sum overflows",
                )
            })?;

        let Ok(encoded_len_usize) = usize::try_from(encoded_len) else {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "encoded chunk length does not fit usize",
            ));
        };
        if encoded_len_usize <= CONTENT_HEADER_LEN {
            return Err(error(
                SnapshotErrorKind::InvalidDeclaration,
                "encoded chunk must contain a non-empty compressed payload",
            ));
        }
        if encoded_len > limits.max_encoded_block_bytes {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "declared encoded chunk exceeds configured maximum",
            ));
        }

        let descriptor = ChunkDescriptor {
            index: descriptor_index,
            raw_len,
            encoded_len,
            sha256,
        };
        summed_compressed = summed_compressed
            .checked_add(u64::from(descriptor.compressed_len()))
            .ok_or_else(|| {
                error(
                    SnapshotErrorKind::LimitExceeded,
                    "compressed chunk sum overflows",
                )
            })?;
        if let Some(max_compressed_payload_bytes) = limits.max_compressed_payload_bytes {
            if summed_compressed > max_compressed_payload_bytes {
                return Err(error(
                    SnapshotErrorKind::LimitExceeded,
                    "summed compressed chunks exceed configured maximum",
                ));
            }
        }
        chunks.push(descriptor);
    }

    if consumed_raw != payload_len {
        return Err(error(
            SnapshotErrorKind::InvalidDeclaration,
            "sum of chunk raw lengths differs from payload length",
        ));
    }
    if summed_compressed != compressed_payload_len {
        return Err(error(
            SnapshotErrorKind::InvalidDeclaration,
            "sum of compressed chunk lengths differs from envelope declaration",
        ));
    }
    if cursor.position() != checksum_offset {
        return Err(error(
            SnapshotErrorKind::InvalidManifest,
            "manifest parser did not end at checksum",
        ));
    }

    Ok(SnapshotManifest {
        core_build_id,
        payload_len,
        compressed_payload_len,
        chunk_size,
        state_sha256,
        chunks,
    })
}

pub(crate) fn decode_content_block(
    bytes: &[u8],
    descriptor: &ChunkDescriptor,
    limits: SnapshotLimits,
) -> Result<Vec<u8>, SnapshotError> {
    let expected_len = usize::try_from(descriptor.encoded_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "encoded block length does not fit usize",
        )
    })?;
    if bytes.len() < expected_len {
        return Err(error(
            SnapshotErrorKind::Truncated,
            "content block is shorter than descriptor declaration",
        ));
    }
    if bytes.len() > expected_len {
        return Err(error(
            SnapshotErrorKind::InvalidContentBlock,
            "content block is longer than descriptor declaration",
        ));
    }
    if descriptor.encoded_len > limits.max_encoded_block_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "content block exceeds configured maximum",
        ));
    }

    let digest = Sha256::digest(bytes);
    if digest.as_slice() != descriptor.sha256.as_slice() {
        return Err(error(
            SnapshotErrorKind::ContentHashMismatch,
            "content block SHA-256 differs from manifest descriptor",
        ));
    }

    let mut cursor = ByteCursor::new(bytes);
    let magic = cursor.read_array::<8>()?;
    if &magic != CONTENT_MAGIC {
        return Err(error(
            SnapshotErrorKind::InvalidContentBlock,
            "content block magic is invalid",
        ));
    }
    let schema_version = cursor.read_u32()?;
    if schema_version != SNAPSHOT_SCHEMA_VERSION {
        return Err(error(
            SnapshotErrorKind::UnsupportedVersion,
            format!("unsupported content block schema version {schema_version}"),
        ));
    }
    let index = cursor.read_u32()?;
    let raw_len = cursor.read_u32()?;
    let compressed_len = cursor.read_u32()?;
    if index != descriptor.index || raw_len != descriptor.raw_len {
        return Err(error(
            SnapshotErrorKind::InvalidContentBlock,
            "content block identity differs from manifest descriptor",
        ));
    }
    if compressed_len != descriptor.compressed_len() {
        return Err(error(
            SnapshotErrorKind::InvalidContentBlock,
            "content block compressed length differs from descriptor",
        ));
    }

    let compressed_len_usize = usize::try_from(compressed_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "compressed block length does not fit usize",
        )
    })?;
    let compressed = cursor.read_exact(compressed_len_usize)?;
    if cursor.remaining_len() != 0 {
        return Err(error(
            SnapshotErrorKind::InvalidContentBlock,
            "content block contains bytes after compressed payload",
        ));
    }

    let raw_len_usize = usize::try_from(raw_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "raw block length does not fit usize",
        )
    })?;
    let raw = zstd::bulk::decompress(compressed, raw_len_usize).map_err(|failure| {
        error(
            SnapshotErrorKind::DecompressionFailed,
            format!("zstd decompression failed: {failure}"),
        )
    })?;
    if raw.len() != raw_len_usize {
        return Err(error(
            SnapshotErrorKind::PayloadLengthMismatch,
            "decompressed block length differs from descriptor",
        ));
    }
    Ok(raw)
}

pub(crate) fn verify_state_digest(
    manifest: &SnapshotManifest,
    actual_len: u64,
    actual_sha256: &[u8; 32],
) -> Result<(), SnapshotError> {
    if actual_len != manifest.payload_len {
        return Err(error(
            SnapshotErrorKind::PayloadLengthMismatch,
            "reconstructed payload length differs from manifest",
        ));
    }
    if actual_sha256.as_slice() != manifest.state_sha256.as_slice() {
        return Err(error(
            SnapshotErrorKind::StateHashMismatch,
            "reconstructed state SHA-256 differs from manifest",
        ));
    }
    Ok(())
}

fn encode_manifest_bytes(manifest: &SnapshotManifest) -> Result<Vec<u8>, SnapshotError> {
    let core_build_id_len = u16::try_from(manifest.core_build_id.len()).map_err(|_| {
        error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId length does not fit u16",
        )
    })?;
    let chunk_count = u32::try_from(manifest.chunks.len()).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "chunk count does not fit u32",
        )
    })?;

    let mut bytes = Vec::new();
    bytes.extend_from_slice(MANIFEST_MAGIC);
    bytes.extend_from_slice(&SNAPSHOT_SCHEMA_VERSION.to_be_bytes());
    bytes.extend_from_slice(&MANIFEST_FLAGS_ZERO.to_be_bytes());
    bytes.extend_from_slice(&core_build_id_len.to_be_bytes());
    bytes.push(ZSTD_CODEC_ID);
    bytes.push(ZSTD_LEVEL_WIRE);
    bytes.extend_from_slice(&manifest.payload_len.to_be_bytes());
    bytes.extend_from_slice(&manifest.compressed_payload_len.to_be_bytes());
    bytes.extend_from_slice(&manifest.chunk_size.to_be_bytes());
    bytes.extend_from_slice(&chunk_count.to_be_bytes());
    bytes.extend_from_slice(&manifest.state_sha256);
    bytes.extend_from_slice(manifest.core_build_id.as_bytes());
    for descriptor in &manifest.chunks {
        bytes.extend_from_slice(&descriptor.index.to_be_bytes());
        bytes.extend_from_slice(&descriptor.raw_len.to_be_bytes());
        bytes.extend_from_slice(&descriptor.encoded_len.to_be_bytes());
        bytes.extend_from_slice(&descriptor.sha256);
    }
    let checksum = Sha256::digest(&bytes);
    bytes.extend_from_slice(&checksum);
    Ok(bytes)
}

fn manifest_encoded_len(
    core_build_id_len: usize,
    chunk_count: usize,
) -> Result<usize, SnapshotError> {
    let descriptor_bytes = chunk_count
        .checked_mul(CHUNK_DESCRIPTOR_LEN)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "manifest descriptor bytes overflow usize",
            )
        })?;
    MANIFEST_FIXED_HEADER_LEN
        .checked_add(core_build_id_len)
        .and_then(|value| value.checked_add(descriptor_bytes))
        .and_then(|value| value.checked_add(CHECKSUM_LEN))
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "manifest length overflows usize",
            )
        })
}

fn validate_limits(limits: SnapshotLimits) -> Result<(), SnapshotError> {
    let minimum_manifest = MANIFEST_FIXED_HEADER_LEN
        .checked_add(CHECKSUM_LEN)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::InvalidLimits,
                "minimum manifest overflows",
            )
        })?;
    let minimum_encoded_block = CONTENT_HEADER_LEN.checked_add(1).ok_or_else(|| {
        error(
            SnapshotErrorKind::InvalidLimits,
            "minimum encoded block overflows",
        )
    })?;

    let maximum_encoded_block = usize::try_from(limits.max_encoded_block_bytes).map_err(|_| {
        error(
            SnapshotErrorKind::InvalidLimits,
            "maximum encoded block does not fit usize",
        )
    })?;

    if limits.max_payload_bytes == Some(0)
        || limits.max_compressed_payload_bytes == Some(0)
        || limits.max_chunk_size == 0
        || limits.max_chunk_count == Some(0)
        || maximum_encoded_block < minimum_encoded_block
        || limits.max_manifest_bytes < minimum_manifest
        || limits.max_core_build_id_bytes == 0
    {
        return Err(error(
            SnapshotErrorKind::InvalidLimits,
            "snapshot limits must be positive and large enough for fixed headers",
        ));
    }
    Ok(())
}

fn validate_core_build_id(
    core_build_id: &str,
    limits: &SnapshotLimits,
) -> Result<(), SnapshotError> {
    let length = core_build_id.len();
    if length == 0 {
        return Err(error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId must not be empty",
        ));
    }
    if length > limits.max_core_build_id_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "coreBuildId length exceeds configured maximum",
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

pub(crate) fn lower_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::new();
    for byte in bytes {
        let high = usize::from(byte >> 4);
        let low = usize::from(byte & 0x0f);
        if let (Some(high_digit), Some(low_digit)) = (HEX.get(high), HEX.get(low)) {
            output.push(char::from(*high_digit));
            output.push(char::from(*low_digit));
        }
    }
    output
}

fn error(kind: SnapshotErrorKind, diagnostic: impl Into<String>) -> SnapshotError {
    SnapshotError::new(kind, diagnostic)
}

struct ByteCursor<'a> {
    bytes: &'a [u8],
    offset: usize,
}

impl<'a> ByteCursor<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    const fn position(&self) -> usize {
        self.offset
    }

    fn remaining_len(&self) -> usize {
        self.bytes.len().saturating_sub(self.offset)
    }

    fn read_exact(&mut self, length: usize) -> Result<&'a [u8], SnapshotError> {
        let end = self.offset.checked_add(length).ok_or_else(|| {
            error(
                SnapshotErrorKind::Truncated,
                "binary cursor length overflows usize",
            )
        })?;
        let value = self.bytes.get(self.offset..end).ok_or_else(|| {
            error(
                SnapshotErrorKind::Truncated,
                "binary input ended before declared field",
            )
        })?;
        self.offset = end;
        Ok(value)
    }

    fn read_array<const N: usize>(&mut self) -> Result<[u8; N], SnapshotError> {
        let bytes = self.read_exact(N)?;
        bytes.try_into().map_err(|_| {
            error(
                SnapshotErrorKind::InvalidManifest,
                "fixed binary field has unexpected length",
            )
        })
    }

    fn read_u8(&mut self) -> Result<u8, SnapshotError> {
        Ok(self.read_array::<1>()?[0])
    }

    fn read_i8(&mut self) -> Result<i8, SnapshotError> {
        Ok(i8::from_be_bytes([self.read_u8()?]))
    }

    fn read_u16(&mut self) -> Result<u16, SnapshotError> {
        Ok(u16::from_be_bytes(self.read_array::<2>()?))
    }

    fn read_u32(&mut self) -> Result<u32, SnapshotError> {
        Ok(u32::from_be_bytes(self.read_array::<4>()?))
    }

    fn read_u64(&mut self) -> Result<u64, SnapshotError> {
        Ok(u64::from_be_bytes(self.read_array::<8>()?))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::error::Error;
    use std::ops::Range;

    const OFF_MAGIC: usize = 0;
    const OFF_CHECKSUM_HEADER_END: usize = 76;

    fn deterministic_mutation(
        bytes: &mut [u8],
        range: Range<usize>,
        value: &[u8],
    ) -> Result<(), Box<dyn Error>> {
        let target = bytes.get_mut(range).ok_or("mutation range is invalid")?;
        target.copy_from_slice(value);
        Ok(())
    }

    fn refresh_checksum(bytes: &mut [u8]) -> Result<(), Box<dyn Error>> {
        let body_len = bytes
            .len()
            .checked_sub(CHECKSUM_LEN)
            .ok_or("manifest is too short for checksum")?;
        let checksum = Sha256::digest(bytes.get(..body_len).ok_or("manifest body is missing")?);
        let target = bytes
            .get_mut(body_len..)
            .ok_or("manifest checksum range is missing")?;
        target.copy_from_slice(&checksum);
        Ok(())
    }

    #[test]
    fn encoding_is_deterministic_and_chunked() -> Result<(), Box<dyn Error>> {
        let payload = vec![b'a'; 300];
        let options = SnapshotOptions::new(64);
        let first = encode_snapshot("core-build-7", &payload, options)?;
        let second = encode_snapshot("core-build-7", &payload, options)?;

        assert_eq!(first.manifest_bytes(), second.manifest_bytes());
        assert_eq!(first.manifest().chunk_count(), 5);
        assert_eq!(first.manifest().payload_len(), 300);
        assert_eq!(first.manifest().core_build_id(), "core-build-7");
        assert_eq!(first.blocks().len(), 5);
        for (left, right) in first.blocks().iter().zip(second.blocks()) {
            assert_eq!(left.key(), right.key());
            assert_eq!(left.bytes(), right.bytes());
            assert_eq!(left.descriptor(), right.descriptor());
        }
        Ok(())
    }

    #[test]
    fn empty_payload_round_trips_without_blocks() -> Result<(), Box<dyn Error>> {
        let encoded = encode_snapshot("core-build-7", &[], SnapshotOptions::default())?;
        assert!(encoded.blocks().is_empty());
        assert_eq!(encoded.manifest().payload_len(), 0);
        assert_eq!(
            SnapshotManifest::decode(encoded.manifest_bytes())?,
            *encoded.manifest()
        );
        Ok(())
    }

    #[test]
    fn manifest_rejects_unknown_version_and_extended_check() -> Result<(), Box<dyn Error>> {
        let encoded = encode_snapshot("core-build-7", &[7, 8, 9], SnapshotOptions::default())?;
        let mut unknown = encoded.manifest_bytes().to_vec();
        deterministic_mutation(
            &mut unknown,
            OFF_SCHEMA_VERSION..OFF_SCHEMA_VERSION.checked_add(4).ok_or("offset overflow")?,
            &2_u32.to_be_bytes(),
        )?;
        assert_eq!(
            SnapshotManifest::decode(&unknown).map(|_| ()),
            Err(error(
                SnapshotErrorKind::UnsupportedVersion,
                "unsupported snapshot schema version 2"
            ))
        );
        Ok(())
    }

    #[test]
    fn manifest_rejects_truncation_trailing_and_bad_checksum() -> Result<(), Box<dyn Error>> {
        let encoded = encode_snapshot("core-build-7", &[1, 2, 3], SnapshotOptions::default())?;

        let mut truncated = encoded.manifest_bytes().to_vec();
        let _ = truncated.pop();
        assert_eq!(
            SnapshotManifest::decode(&truncated)
                .map(|_| ())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::Truncated)
        );

        let mut trailing = encoded.manifest_bytes().to_vec();
        trailing.push(0);
        assert_eq!(
            SnapshotManifest::decode(&trailing)
                .map(|_| ())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::TrailingBytes)
        );

        let mut bad_checksum = encoded.manifest_bytes().to_vec();
        let last = bad_checksum
            .last_mut()
            .ok_or("manifest checksum is missing")?;
        *last ^= 0xff;
        assert_eq!(
            SnapshotManifest::decode(&bad_checksum)
                .map(|_| ())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::ManifestHashMismatch)
        );
        Ok(())
    }

    #[test]
    fn manifest_rejects_duplicate_chunk_descriptor() -> Result<(), Box<dyn Error>> {
        let payload = vec![b'z'; 128];
        let encoded = encode_snapshot("core-build-7", &payload, SnapshotOptions::new(64))?;
        let mut duplicate = encoded.manifest_bytes().to_vec();
        let first_start = OFF_CHECKSUM_HEADER_END
            .checked_add(encoded.manifest().core_build_id().len())
            .ok_or("descriptor offset overflow")?;
        let first_end = first_start
            .checked_add(CHUNK_DESCRIPTOR_LEN)
            .ok_or("descriptor end overflow")?;
        let second_end = first_end
            .checked_add(CHUNK_DESCRIPTOR_LEN)
            .ok_or("second descriptor end overflow")?;
        let first_descriptor = duplicate
            .get(first_start..first_end)
            .ok_or("first descriptor is missing")?
            .to_vec();
        let second_descriptor = duplicate
            .get_mut(first_end..second_end)
            .ok_or("second descriptor is missing")?;
        second_descriptor.copy_from_slice(&first_descriptor);
        refresh_checksum(&mut duplicate)?;

        assert_eq!(
            SnapshotManifest::decode(&duplicate)
                .map(|_| ())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::DuplicateChunk)
        );
        Ok(())
    }

    #[test]
    fn manifest_rejects_over_limit_declarations() -> Result<(), Box<dyn Error>> {
        let encoded = encode_snapshot("core-build-7", &[1, 2, 3], SnapshotOptions::default())?;
        let limits = SnapshotLimits::default()
            .with_max_payload_bytes(8)
            .with_max_chunk_count(2);
        let mut over_payload = encoded.manifest_bytes().to_vec();
        deterministic_mutation(
            &mut over_payload,
            OFF_PAYLOAD_LEN..OFF_PAYLOAD_LEN.checked_add(8).ok_or("offset overflow")?,
            &u64::MAX.to_be_bytes(),
        )?;
        refresh_checksum(&mut over_payload)?;
        assert_eq!(
            SnapshotManifest::decode_with_limits(&over_payload, limits)
                .map(|_| ())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::LimitExceeded)
        );

        let mut many_chunks = encoded.manifest_bytes().to_vec();
        deterministic_mutation(
            &mut many_chunks,
            OFF_CHUNK_COUNT..OFF_CHUNK_COUNT.checked_add(4).ok_or("offset overflow")?,
            &u32::MAX.to_be_bytes(),
        )?;
        refresh_checksum(&mut many_chunks)?;
        assert_eq!(
            SnapshotManifest::decode_with_limits(&many_chunks, limits)
                .map(|_| ())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::LimitExceeded)
        );
        Ok(())
    }

    #[test]
    fn default_limits_accept_state_and_compressed_totals_over_one_gibibyte(
    ) -> Result<(), Box<dyn Error>> {
        const ONE_GIBIBYTE: u64 = 1_073_741_824;
        const CHUNK_SIZE: u32 = 16_777_216;
        let payload_len = ONE_GIBIBYTE.checked_add(1).ok_or("payload overflow")?;
        let chunk_count = payload_len.div_ceil(u64::from(CHUNK_SIZE));
        let chunk_count_u32 = u32::try_from(chunk_count)?;
        let encoded_len = CHUNK_SIZE
            .checked_add(24)
            .ok_or("encoded length overflow")?;
        let compressed_payload_len = u64::from(CHUNK_SIZE)
            .checked_mul(chunk_count)
            .ok_or("compressed payload overflow")?;
        let mut chunks = Vec::new();
        for ordinal in 0..chunk_count_u32 {
            let consumed = u64::from(ordinal)
                .checked_mul(u64::from(CHUNK_SIZE))
                .ok_or("consumed length overflow")?;
            let remaining = payload_len
                .checked_sub(consumed)
                .ok_or("length underflow")?;
            let raw_len = u32::try_from(remaining.min(u64::from(CHUNK_SIZE)))?;
            let sha256: [u8; 32] = Sha256::digest(ordinal.to_be_bytes()).into();
            chunks.push(ChunkDescriptor {
                index: ordinal,
                raw_len,
                encoded_len,
                sha256,
            });
        }
        let manifest = SnapshotManifest {
            core_build_id: "core-build-large".to_owned(),
            payload_len,
            compressed_payload_len,
            chunk_size: CHUNK_SIZE,
            state_sha256: [0x5a; 32],
            chunks,
        };
        let encoded = manifest.encode()?;
        let limits = SnapshotLimits::default();

        assert_eq!(limits.payload_limit(), None);
        assert_eq!(limits.compressed_payload_limit(), None);
        assert_eq!(limits.chunk_count_limit(), None);
        assert!(manifest.payload_len() > ONE_GIBIBYTE);
        assert!(manifest.compressed_payload_len() > ONE_GIBIBYTE);
        assert_eq!(
            SnapshotManifest::decode_with_limits(&encoded, limits)?,
            manifest
        );
        Ok(())
    }

    #[test]
    fn content_block_rejects_bad_hash_and_truncation() -> Result<(), Box<dyn Error>> {
        let encoded = encode_snapshot("core-build-7", &[1, 2, 3], SnapshotOptions::default())?;
        let block = encoded.blocks().first().ok_or("content block is missing")?;
        let descriptor = block.descriptor();

        let mut bad_hash = block.bytes().to_vec();
        let first = bad_hash.first_mut().ok_or("block header is missing")?;
        *first ^= 0xff;
        assert_eq!(
            decode_content_block(&bad_hash, descriptor, SnapshotLimits::default())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::ContentHashMismatch)
        );

        let mut truncated = block.bytes().to_vec();
        let _ = truncated.pop();
        assert_eq!(
            decode_content_block(&truncated, descriptor, SnapshotLimits::default())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::Truncated)
        );
        Ok(())
    }

    #[test]
    fn manifest_magic_is_fixed() -> Result<(), Box<dyn Error>> {
        let encoded = encode_snapshot("core-build-7", &[1], SnapshotOptions::default())?;
        let mut bad_magic = encoded.manifest_bytes().to_vec();
        deterministic_mutation(
            &mut bad_magic,
            OFF_MAGIC..OFF_MAGIC.checked_add(8).ok_or("offset overflow")?,
            b"BADMAGIC",
        )?;
        assert_eq!(
            SnapshotManifest::decode(&bad_magic)
                .map(|_| ())
                .err()
                .map(|value| value.kind()),
            Some(SnapshotErrorKind::InvalidManifest)
        );
        Ok(())
    }
}
