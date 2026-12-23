//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/src/fragment.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   把大载荷显式拆成带偏移、下标、总数和整包 SHA-256 的分片，并用有界单 owner 重组器完成
//!   乱序接收、重复/缺口/重叠检查与摘要校验。
//!
//! 边界与不变量：
//!   分片元数据在一次传输内不可变化；同一 chunk 下标只允许到达一次；重组只在全部区间连续覆盖
//!   `[0,total_bytes)` 且 SHA-256 匹配后返回完整字节。失败不返回部分载荷。
//!
//! 已知风险：
//!   当前分片 API 面向 spike，chunk 会各复制一次并在完成时拼接到最终 Vec；生产流式接口需直接
//!   写入调用方提供的缓冲或文件段，避免同时保留分片与整包副本。
//!
//! 最近修改：2026-12-19 21:34:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::codec::validate_payload_fields;
use crate::{
    FrameDirection, LiveOperation, PayloadFragment, ProtocolError, MAX_FRAGMENT_CHUNK_BYTES,
    MAX_TRANSFER_ID_BYTES, SCHEMA_VERSION,
};
use sha2::{Digest, Sha256};

const DEFAULT_MAX_TRANSFER_BYTES: u64 = 64 * 1024 * 1024;
const DEFAULT_MAX_CHUNKS: u32 = 65_536;

/// 重组器接受的显式资源边界。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ReassemblyLimits {
    /// 单个 transfer 允许声明的最大总字节数。
    pub max_transfer_bytes: u64,
    /// 单个 chunk 允许携带的最大字节数。
    pub max_chunk_bytes: usize,
    /// 单个 transfer 允许的最大分片数。
    pub max_chunks: u32,
}

impl ReassemblyLimits {
    /// 构造调用方显式设置的重组边界。
    #[must_use]
    pub const fn new(max_transfer_bytes: u64, max_chunk_bytes: usize, max_chunks: u32) -> Self {
        Self {
            max_transfer_bytes,
            max_chunk_bytes,
            max_chunks,
        }
    }
}

impl Default for ReassemblyLimits {
    fn default() -> Self {
        Self {
            max_transfer_bytes: DEFAULT_MAX_TRANSFER_BYTES,
            max_chunk_bytes: MAX_FRAGMENT_CHUNK_BYTES,
            max_chunks: DEFAULT_MAX_CHUNKS,
        }
    }
}

/// 单个 transfer 的分片重组器。
#[derive(Debug)]
pub struct FragmentAssembler {
    limits: ReassemblyLimits,
    metadata: Option<TransferMetadata>,
    chunks: Vec<Option<StoredChunk>>,
    received: u32,
    complete: bool,
}

impl FragmentAssembler {
    /// 创建只接受一个 transfer ID 的重组器。
    #[must_use]
    pub fn new(limits: ReassemblyLimits) -> Self {
        Self {
            limits,
            metadata: None,
            chunks: Vec::new(),
            received: 0,
            complete: false,
        }
    }

    /// 返回当前配置的单 transfer 资源边界。
    #[must_use]
    pub const fn limits(&self) -> ReassemblyLimits {
        self.limits
    }

    /// 接收一个分片；仅在全部收齐且摘要匹配时返回完整载荷。
    pub fn accept(&mut self, fragment: &PayloadFragment) -> Result<Option<Vec<u8>>, ProtocolError> {
        if self.complete {
            return Err(ProtocolError::TransferAlreadyComplete);
        }
        validate_payload_fields(
            &fragment.transfer_id,
            fragment.total_bytes,
            fragment.payload_offset,
            fragment.chunk_index,
            fragment.chunk_count,
            &fragment.payload_sha256,
            &fragment.chunk,
        )?;
        self.enforce_limits(fragment)?;

        if let Some(expected) = self.metadata.as_ref() {
            compare_metadata(expected, fragment)?;
        } else {
            let slot_count =
                usize::try_from(fragment.chunk_count).map_err(|_| ProtocolError::LengthOverflow)?;
            let mut chunks = Vec::new();
            chunks.resize_with(slot_count, || None);
            self.metadata = Some(TransferMetadata {
                transfer_id: fragment.transfer_id.clone(),
                total_bytes: fragment.total_bytes,
                chunk_count: fragment.chunk_count,
                payload_sha256: fragment.payload_sha256,
                operation: fragment.operation,
                direction: fragment.direction,
                schema_version: fragment.schema_version,
            });
            self.chunks = chunks;
        }

        let slot_index =
            usize::try_from(fragment.chunk_index).map_err(|_| ProtocolError::LengthOverflow)?;
        let slot = self
            .chunks
            .get_mut(slot_index)
            .ok_or(ProtocolError::ChunkIndexOutOfRange {
                index: fragment.chunk_index,
                count: fragment.chunk_count,
            })?;
        if slot.is_some() {
            return Err(ProtocolError::DuplicateChunk {
                index: fragment.chunk_index,
            });
        }
        *slot = Some(StoredChunk {
            offset: fragment.payload_offset,
            bytes: fragment.chunk.clone(),
        });
        self.received = self
            .received
            .checked_add(1)
            .ok_or(ProtocolError::LengthOverflow)?;

        if self.received != fragment.chunk_count {
            return Ok(None);
        }
        self.finish().map(Some)
    }

    fn enforce_limits(&self, fragment: &PayloadFragment) -> Result<(), ProtocolError> {
        if fragment.total_bytes > self.limits.max_transfer_bytes {
            return Err(ProtocolError::LimitExceeded {
                limit: "total_bytes",
                actual: fragment.total_bytes,
                maximum: self.limits.max_transfer_bytes,
            });
        }
        let chunk_length =
            u64::try_from(fragment.chunk.len()).map_err(|_| ProtocolError::LengthOverflow)?;
        let maximum_chunk = u64::try_from(self.limits.max_chunk_bytes)
            .map_err(|_| ProtocolError::LengthOverflow)?;
        if chunk_length > maximum_chunk {
            return Err(ProtocolError::LimitExceeded {
                limit: "chunk_bytes",
                actual: chunk_length,
                maximum: maximum_chunk,
            });
        }
        if fragment.chunk_count > self.limits.max_chunks {
            return Err(ProtocolError::LimitExceeded {
                limit: "chunk_count",
                actual: u64::from(fragment.chunk_count),
                maximum: u64::from(self.limits.max_chunks),
            });
        }
        Ok(())
    }

    fn finish(&mut self) -> Result<Vec<u8>, ProtocolError> {
        let metadata = self
            .metadata
            .as_ref()
            .ok_or(ProtocolError::EmptyFragmentSequence)?;
        let total_bytes = metadata.total_bytes;
        let expected_digest = metadata.payload_sha256;
        let total_usize =
            usize::try_from(total_bytes).map_err(|_| ProtocolError::LengthOverflow)?;

        let assembled = {
            let mut ordered = self
                .chunks
                .iter()
                .filter_map(Option::as_ref)
                .collect::<Vec<_>>();
            ordered.sort_by_key(|chunk| chunk.offset);

            let mut cursor = 0u64;
            for chunk in &ordered {
                if chunk.offset != cursor {
                    return Err(ProtocolError::ChunkLayoutInvalid {
                        expected_offset: cursor,
                        actual_offset: chunk.offset,
                    });
                }
                let length =
                    u64::try_from(chunk.bytes.len()).map_err(|_| ProtocolError::LengthOverflow)?;
                cursor = cursor
                    .checked_add(length)
                    .ok_or(ProtocolError::LengthOverflow)?;
            }
            if cursor != total_bytes {
                return Err(ProtocolError::ChunkCoverageMismatch {
                    expected_total: total_bytes,
                    actual_total: cursor,
                });
            }

            let mut output = Vec::with_capacity(total_usize);
            for chunk in ordered {
                output.extend_from_slice(&chunk.bytes);
            }
            output
        };

        let digest = Sha256::digest(&assembled);
        let mut actual_digest = [0u8; 32];
        actual_digest.copy_from_slice(digest.as_slice());
        if actual_digest != expected_digest {
            return Err(ProtocolError::DigestMismatch);
        }

        self.complete = true;
        self.chunks.clear();
        Ok(assembled)
    }
}

/// 把一个载荷显式切分为可独立编码传输的分片。
pub fn fragment_payload(
    transfer_id: &str,
    payload: &[u8],
    chunk_bytes: usize,
) -> Result<Vec<PayloadFragment>, ProtocolError> {
    fragment_frame_payload(
        transfer_id,
        LiveOperation::INITIALIZE,
        FrameDirection::Request,
        payload,
        chunk_bytes,
    )
}

/// 把一个逻辑帧字节流显式切分为带操作、方向和 schema 版本的分片。
pub fn fragment_frame_payload(
    transfer_id: &str,
    operation: LiveOperation,
    direction: FrameDirection,
    payload: &[u8],
    chunk_bytes: usize,
) -> Result<Vec<PayloadFragment>, ProtocolError> {
    let transfer_id_length = transfer_id.len();
    if transfer_id_length == 0 || transfer_id_length > MAX_TRANSFER_ID_BYTES {
        return Err(ProtocolError::InvalidTransferIdLength {
            actual: transfer_id_length,
            minimum: 1,
            maximum: MAX_TRANSFER_ID_BYTES,
        });
    }
    if chunk_bytes == 0 || chunk_bytes > MAX_FRAGMENT_CHUNK_BYTES {
        return Err(ProtocolError::InvalidChunkSize {
            actual: chunk_bytes,
            maximum: MAX_FRAGMENT_CHUNK_BYTES,
        });
    }

    let total_bytes = u64::try_from(payload.len()).map_err(|_| ProtocolError::LengthOverflow)?;
    let digest = Sha256::digest(payload);
    let mut digest_bytes = [0u8; 32];
    digest_bytes.copy_from_slice(digest.as_slice());

    if payload.is_empty() {
        return Ok(vec![PayloadFragment {
            transfer_id: transfer_id.to_owned(),
            total_bytes: 0,
            payload_offset: 0,
            chunk_index: 0,
            chunk_count: 1,
            payload_sha256: digest_bytes,
            chunk: Vec::new(),
            operation,
            direction,
            schema_version: u32::from(SCHEMA_VERSION),
        }]);
    }

    let chunk_count_usize = payload.len().div_ceil(chunk_bytes);
    let chunk_count =
        u32::try_from(chunk_count_usize).map_err(|_| ProtocolError::LengthOverflow)?;
    let mut fragments = Vec::with_capacity(chunk_count_usize);
    for (index, chunk) in payload.chunks(chunk_bytes).enumerate() {
        let chunk_index = u32::try_from(index).map_err(|_| ProtocolError::LengthOverflow)?;
        let payload_offset_usize = index
            .checked_mul(chunk_bytes)
            .ok_or(ProtocolError::LengthOverflow)?;
        let payload_offset =
            u64::try_from(payload_offset_usize).map_err(|_| ProtocolError::LengthOverflow)?;
        let fragment = PayloadFragment {
            transfer_id: transfer_id.to_owned(),
            total_bytes,
            payload_offset,
            chunk_index,
            chunk_count,
            payload_sha256: digest_bytes,
            chunk: chunk.to_vec(),
            operation,
            direction,
            schema_version: u32::from(SCHEMA_VERSION),
        };
        validate_payload_fields(
            &fragment.transfer_id,
            fragment.total_bytes,
            fragment.payload_offset,
            fragment.chunk_index,
            fragment.chunk_count,
            &fragment.payload_sha256,
            &fragment.chunk,
        )?;
        fragments.push(fragment);
    }
    Ok(fragments)
}

/// 使用给定边界重组一组分片；分片可乱序，但必须完整、连续且摘要匹配。
pub fn reassemble_payload(
    fragments: &[PayloadFragment],
    limits: ReassemblyLimits,
) -> Result<Vec<u8>, ProtocolError> {
    if fragments.is_empty() {
        return Err(ProtocolError::EmptyFragmentSequence);
    }

    let mut assembler = FragmentAssembler::new(limits);
    let mut completed = None;
    for fragment in fragments {
        if let Some(payload) = assembler.accept(fragment)? {
            completed = Some(payload);
        }
    }
    match completed {
        Some(payload) => Ok(payload),
        None => {
            let expected = assembler
                .metadata
                .as_ref()
                .map_or(0, |metadata| metadata.chunk_count);
            Err(ProtocolError::MissingChunks {
                received: assembler.received,
                expected,
            })
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct TransferMetadata {
    transfer_id: String,
    total_bytes: u64,
    chunk_count: u32,
    payload_sha256: [u8; 32],
    operation: LiveOperation,
    direction: FrameDirection,
    schema_version: u32,
}

#[derive(Debug)]
struct StoredChunk {
    offset: u64,
    bytes: Vec<u8>,
}

fn compare_metadata(
    expected: &TransferMetadata,
    actual: &PayloadFragment,
) -> Result<(), ProtocolError> {
    if expected.transfer_id != actual.transfer_id {
        return Err(ProtocolError::FragmentMetadataMismatch("transfer_id"));
    }
    if expected.total_bytes != actual.total_bytes {
        return Err(ProtocolError::FragmentMetadataMismatch("total_bytes"));
    }
    if expected.chunk_count != actual.chunk_count {
        return Err(ProtocolError::FragmentMetadataMismatch("chunk_count"));
    }
    if expected.payload_sha256 != actual.payload_sha256 {
        return Err(ProtocolError::FragmentMetadataMismatch("payload_sha256"));
    }
    if expected.operation != actual.operation {
        return Err(ProtocolError::FragmentMetadataMismatch("operation"));
    }
    if expected.direction != actual.direction {
        return Err(ProtocolError::FragmentMetadataMismatch("direction"));
    }
    if expected.schema_version != actual.schema_version {
        return Err(ProtocolError::FragmentMetadataMismatch("schema_version"));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{fragment_payload, reassemble_payload, FragmentAssembler, ReassemblyLimits};
    use crate::{
        decode_payload_fragment, encode_payload_fragment, ProtocolError, MAX_FRAGMENT_CHUNK_BYTES,
        MAX_TRANSFER_ID_BYTES,
    };

    fn sample_payload(length: usize) -> Vec<u8> {
        (0..length)
            .map(|index| u8::try_from(index % 251).unwrap_or(0))
            .collect()
    }

    fn default_limits() -> ReassemblyLimits {
        ReassemblyLimits::new(1_048_576, MAX_FRAGMENT_CHUNK_BYTES, 1024)
    }

    #[test]
    fn fragmented_messages_roundtrip_and_reassemble_out_of_order() {
        let payload = sample_payload(200_003);
        let fragments = fragment_payload("transfer-001", &payload, 16_384);
        assert!(fragments.is_ok());
        let Ok(fragments) = fragments else {
            return;
        };
        assert!(fragments.len() > 1);

        for fragment in &fragments {
            assert_eq!(
                encode_payload_fragment(fragment).and_then(|wire| decode_payload_fragment(&wire)),
                Ok(fragment.clone())
            );
        }

        let reversed = fragments.iter().rev().cloned().collect::<Vec<_>>();
        let assembled = reassemble_payload(&reversed, default_limits());
        assert_eq!(assembled, Ok(payload));
    }

    #[test]
    fn assembler_waits_for_final_chunk() {
        let payload = sample_payload(4097);
        let fragments = fragment_payload("stream-transfer", &payload, 1024);
        assert!(fragments.is_ok());
        let Ok(fragments) = fragments else {
            return;
        };
        let mut assembler = FragmentAssembler::new(default_limits());
        let mut completed = None;

        for fragment in fragments.iter().rev() {
            let result = assembler.accept(fragment);
            assert!(result.is_ok());
            let Ok(maybe_payload) = result else {
                return;
            };
            if let Some(value) = maybe_payload {
                completed = Some(value);
            } else {
                assert!(completed.is_none());
            }
        }
        assert_eq!(completed, Some(payload));
    }

    #[test]
    fn empty_payload_uses_one_explicit_fragment() {
        let fragments = fragment_payload("empty-transfer", &[], 1024);
        assert!(fragments.is_ok());
        let Ok(fragments) = fragments else {
            return;
        };
        assert_eq!(fragments.len(), 1);
        let Some(fragment) = fragments.first() else {
            return;
        };
        assert_eq!(fragment.total_bytes, 0);
        assert_eq!(fragment.chunk_count, 1);
        assert_eq!(fragment.payload_offset, 0);
        assert_eq!(
            reassemble_payload(&fragments, default_limits()),
            Ok(Vec::new())
        );
        assert_eq!(
            encode_payload_fragment(fragment).and_then(|wire| decode_payload_fragment(&wire)),
            Ok(fragment.clone())
        );
    }

    #[test]
    fn duplicate_and_conflicting_fragments_fail_closed() {
        let payload = sample_payload(100);
        let fragments = fragment_payload("duplicate", &payload, 25);
        assert!(fragments.is_ok());
        let Ok(fragments) = fragments else {
            return;
        };
        let Some(first) = fragments.first() else {
            return;
        };
        let mut assembler = FragmentAssembler::new(default_limits());
        assert_eq!(assembler.accept(first), Ok(None));
        assert_eq!(
            assembler.accept(first),
            Err(ProtocolError::DuplicateChunk { index: 0 })
        );

        let Some(second) = fragments.get(1) else {
            return;
        };
        let mut changed_id = second.clone();
        changed_id.transfer_id = "different".to_owned();
        let mut second_assembler = FragmentAssembler::new(default_limits());
        assert_eq!(second_assembler.accept(first), Ok(None));
        assert_eq!(
            second_assembler.accept(&changed_id),
            Err(ProtocolError::FragmentMetadataMismatch("transfer_id"))
        );
    }

    #[test]
    fn layout_gap_digest_error_and_missing_chunks_fail_closed() {
        let payload = sample_payload(100);
        let fragments = fragment_payload("layout", &payload, 25);
        assert!(fragments.is_ok());
        let Ok(fragments) = fragments else {
            return;
        };

        let mut gapped = fragments.clone();
        if let Some(second) = gapped.get_mut(1) {
            second.payload_offset = second.payload_offset.saturating_add(1);
        }
        assert!(matches!(
            reassemble_payload(&gapped, default_limits()),
            Err(ProtocolError::ChunkLayoutInvalid {
                expected_offset: 25,
                actual_offset: 26
            })
        ));

        let mut corrupted = fragments.clone();
        if let Some(first) = corrupted.first_mut() {
            first.chunk[0] ^= 0xff;
        }
        assert_eq!(
            reassemble_payload(&corrupted, default_limits()),
            Err(ProtocolError::DigestMismatch)
        );

        let partial = &fragments[..2];
        assert_eq!(
            reassemble_payload(partial, default_limits()),
            Err(ProtocolError::MissingChunks {
                received: 2,
                expected: 4
            })
        );
    }

    #[test]
    fn fragment_boundaries_and_limits_are_explicit() {
        let empty_id = fragment_payload("", &[1, 2, 3], 2);
        assert!(matches!(
            empty_id,
            Err(ProtocolError::InvalidTransferIdLength {
                actual: 0,
                minimum: 1,
                maximum: MAX_TRANSFER_ID_BYTES
            })
        ));

        let oversized_id = "x".repeat(MAX_TRANSFER_ID_BYTES.saturating_add(1));
        assert!(matches!(
            fragment_payload(&oversized_id, &[1, 2, 3], 2),
            Err(ProtocolError::InvalidTransferIdLength { .. })
        ));

        assert!(matches!(
            fragment_payload("id", &[1, 2, 3], 0),
            Err(ProtocolError::InvalidChunkSize { actual: 0, .. })
        ));
        assert!(matches!(
            fragment_payload("id", &[1, 2, 3], MAX_FRAGMENT_CHUNK_BYTES.saturating_add(1)),
            Err(ProtocolError::InvalidChunkSize { .. })
        ));

        let payload = sample_payload(100);
        let fragments = fragment_payload("limits", &payload, 25);
        assert!(fragments.is_ok());
        let Ok(fragments) = fragments else {
            return;
        };
        let Some(first) = fragments.first() else {
            return;
        };

        let mut total_limit_assembler = FragmentAssembler::new(ReassemblyLimits::new(99, 25, 4));
        assert!(matches!(
            total_limit_assembler.accept(first),
            Err(ProtocolError::LimitExceeded {
                limit: "total_bytes",
                actual: 100,
                maximum: 99
            })
        ));

        let mut chunk_limit_assembler = FragmentAssembler::new(ReassemblyLimits::new(100, 24, 4));
        assert!(matches!(
            chunk_limit_assembler.accept(first),
            Err(ProtocolError::LimitExceeded {
                limit: "chunk_bytes",
                actual: 25,
                maximum: 24
            })
        ));

        let mut count_limit_assembler = FragmentAssembler::new(ReassemblyLimits::new(100, 25, 3));
        assert!(matches!(
            count_limit_assembler.accept(first),
            Err(ProtocolError::LimitExceeded {
                limit: "chunk_count",
                actual: 4,
                maximum: 3
            })
        ));
    }

    #[test]
    fn invalid_fragment_fields_are_rejected_before_wire_encoding() {
        let payload = sample_payload(20);
        let fragments = fragment_payload("invalid-fields", &payload, 10);
        assert!(fragments.is_ok());
        let Ok(fragments) = fragments else {
            return;
        };
        let Some(first) = fragments.first() else {
            return;
        };

        let mut bad_count = first.clone();
        bad_count.chunk_count = 0;
        assert!(matches!(
            encode_payload_fragment(&bad_count),
            Err(ProtocolError::InvalidChunkCount { .. })
        ));

        let mut bad_index = first.clone();
        bad_index.chunk_index = bad_index.chunk_count;
        assert!(matches!(
            encode_payload_fragment(&bad_index),
            Err(ProtocolError::ChunkIndexOutOfRange { .. })
        ));

        let mut bad_range = first.clone();
        bad_range.payload_offset = bad_range.total_bytes;
        assert!(matches!(
            encode_payload_fragment(&bad_range),
            Err(ProtocolError::ChunkRangeOutOfRange { .. })
        ));
    }
}
