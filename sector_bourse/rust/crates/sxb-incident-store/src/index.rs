//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/src/index.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   定义不可变 incident 记录的公开元数据，并按固定二进制布局编解码唯一提交索引。
//!
//! 边界与不变量：
//!   索引只保存递增序号、包字节数和完整文件 SHA-256，不内嵌诊断文本或任意路径；
//!   尾 SHA-256、精确长度、条目配额、严格递增序号和总字节配额在任何分配或发布前校验。
//!
//! 失败语义：
//!   任一 magic、版本、长度、摘要、序号、计数或配额不一致都返回 `StoreError::IndexCorrupt`，
//!   不会跳过坏条目后继续加载。
//!
//! 最近修改：2026-12-19 22:06:27 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::{IndexCorruption, StoreError, StorePolicy};
use sha2::{Digest, Sha256};
use sxb_incident::{Sha256Digest, MAX_PACKAGE_BYTES};

const INDEX_MAGIC: &[u8; 8] = b"SXBINIDX";
const INDEX_VERSION: u16 = 1;
const HEADER_LEN: usize = 14;
const ENTRY_LEN: usize = 48;
const CHECKSUM_LEN: usize = 32;

/// 一条已提交 incident 包的不含文本元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StoredIncident {
    sequence: u64,
    package_bytes: u64,
    file_sha256: Sha256Digest,
}

impl StoredIncident {
    pub(crate) const fn new(sequence: u64, package_bytes: u64, file_sha256: Sha256Digest) -> Self {
        Self {
            sequence,
            package_bytes,
            file_sha256,
        }
    }

    /// 返回严格递增的发布序号。
    #[must_use]
    pub const fn sequence(&self) -> u64 {
        self.sequence
    }

    /// 返回完整 incident 包字节数。
    #[must_use]
    pub const fn package_bytes(&self) -> u64 {
        self.package_bytes
    }

    /// 返回完整包文件内容的 SHA-256。
    #[must_use]
    pub const fn file_sha256(&self) -> Sha256Digest {
        self.file_sha256
    }
}

pub(crate) fn encode_index(entries: &[StoredIncident]) -> Result<Vec<u8>, StoreError> {
    let entry_count = u32::try_from(entries.len()).map_err(|_| StoreError::IndexEncodeOverflow)?;
    let entries_len = entries
        .len()
        .checked_mul(ENTRY_LEN)
        .ok_or(StoreError::IndexEncodeOverflow)?;
    let prefix_len = HEADER_LEN
        .checked_add(entries_len)
        .ok_or(StoreError::IndexEncodeOverflow)?;
    let total_len = prefix_len
        .checked_add(CHECKSUM_LEN)
        .ok_or(StoreError::IndexEncodeOverflow)?;
    let mut bytes = Vec::new();
    bytes
        .try_reserve_exact(total_len)
        .map_err(|_| StoreError::IndexEncodeOverflow)?;
    bytes.extend_from_slice(INDEX_MAGIC);
    bytes.extend_from_slice(&INDEX_VERSION.to_be_bytes());
    bytes.extend_from_slice(&entry_count.to_be_bytes());
    for entry in entries {
        bytes.extend_from_slice(&entry.sequence.to_be_bytes());
        bytes.extend_from_slice(&entry.package_bytes.to_be_bytes());
        bytes.extend_from_slice(entry.file_sha256.as_bytes());
    }
    let checksum = Sha256::digest(&bytes);
    bytes.extend_from_slice(&checksum);
    Ok(bytes)
}

pub(crate) fn decode_index(
    bytes: &[u8],
    policy: &StorePolicy,
) -> Result<Vec<StoredIncident>, StoreError> {
    let minimum = HEADER_LEN
        .checked_add(CHECKSUM_LEN)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    if bytes.len() < minimum {
        return Err(StoreError::IndexCorrupt(IndexCorruption::LengthTooShort {
            minimum,
            actual: bytes.len(),
        }));
    }
    let header = bytes.get(..HEADER_LEN).ok_or(StoreError::IndexCorrupt(
        IndexCorruption::LengthTooShort {
            minimum,
            actual: bytes.len(),
        },
    ))?;
    if header.get(..8) != Some(INDEX_MAGIC.as_slice()) {
        return Err(StoreError::IndexCorrupt(IndexCorruption::InvalidMagic));
    }
    let version = read_u16(header, 8)?;
    if version != INDEX_VERSION {
        return Err(StoreError::IndexCorrupt(
            IndexCorruption::UnsupportedVersion(version),
        ));
    }
    let declared_count = read_u32(header, 10)?;
    let count = usize::try_from(declared_count).map_err(|_| {
        StoreError::IndexCorrupt(IndexCorruption::InvalidEntryCount {
            count: u64::from(declared_count),
        })
    })?;
    if count > policy.max_files() {
        return Err(StoreError::IndexCorrupt(
            IndexCorruption::InvalidEntryCount {
                count: u64::from(declared_count),
            },
        ));
    }
    let entries_len = count
        .checked_mul(ENTRY_LEN)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let expected = HEADER_LEN
        .checked_add(entries_len)
        .and_then(|value| value.checked_add(CHECKSUM_LEN))
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    if bytes.len() != expected {
        return Err(StoreError::IndexCorrupt(IndexCorruption::LengthMismatch {
            expected,
            actual: bytes.len(),
        }));
    }
    let checksum_offset = expected
        .checked_sub(CHECKSUM_LEN)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let payload = bytes
        .get(..checksum_offset)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let supplied_checksum = bytes
        .get(checksum_offset..)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let computed_checksum = Sha256::digest(payload);
    if supplied_checksum != computed_checksum.as_slice() {
        return Err(StoreError::IndexCorrupt(IndexCorruption::ChecksumMismatch));
    }

    let mut entries = Vec::new();
    entries
        .try_reserve_exact(count)
        .map_err(|_| StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let mut offset = HEADER_LEN;
    let mut previous = 0_u64;
    let mut total_bytes = 0_u64;
    for _ in 0..count {
        let sequence = read_u64(payload, offset)?;
        let package_bytes = read_u64(payload, offset.saturating_add(8))?;
        let digest_offset = offset
            .checked_add(16)
            .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
        let digest_end = digest_offset
            .checked_add(32)
            .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
        let digest_slice = payload
            .get(digest_offset..digest_end)
            .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
        let digest_array: [u8; 32] = digest_slice
            .try_into()
            .map_err(|_| StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
        if sequence == 0 {
            return Err(StoreError::IndexCorrupt(IndexCorruption::ZeroSequence));
        }
        if sequence <= previous {
            return Err(StoreError::IndexCorrupt(
                IndexCorruption::NonIncreasingSequence {
                    previous,
                    current: sequence,
                },
            ));
        }
        let maximum_package_bytes = u64::try_from(MAX_PACKAGE_BYTES).unwrap_or(u64::MAX);
        if package_bytes == 0 || package_bytes > maximum_package_bytes {
            return Err(StoreError::IndexCorrupt(
                IndexCorruption::PackageLengthOutOfRange {
                    sequence,
                    package_bytes,
                },
            ));
        }
        total_bytes = total_bytes
            .checked_add(package_bytes)
            .ok_or(StoreError::IndexCorrupt(
                IndexCorruption::TotalBytesOverflow,
            ))?;
        entries.push(StoredIncident::new(
            sequence,
            package_bytes,
            Sha256Digest::from_bytes(digest_array),
        ));
        previous = sequence;
        offset = digest_end;
    }
    if total_bytes > policy.max_bytes() {
        return Err(StoreError::IndexCorrupt(
            IndexCorruption::TotalBytesExceedPolicy {
                total_bytes,
                max_bytes: policy.max_bytes(),
            },
        ));
    }
    Ok(entries)
}

fn read_u16(bytes: &[u8], offset: usize) -> Result<u16, StoreError> {
    let end = offset
        .checked_add(2)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let value = bytes
        .get(offset..end)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let array: [u8; 2] = value
        .try_into()
        .map_err(|_| StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    Ok(u16::from_be_bytes(array))
}

fn read_u32(bytes: &[u8], offset: usize) -> Result<u32, StoreError> {
    let end = offset
        .checked_add(4)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let value = bytes
        .get(offset..end)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let array: [u8; 4] = value
        .try_into()
        .map_err(|_| StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    Ok(u32::from_be_bytes(array))
}

fn read_u64(bytes: &[u8], offset: usize) -> Result<u64, StoreError> {
    let end = offset
        .checked_add(8)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let value = bytes
        .get(offset..end)
        .ok_or(StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    let array: [u8; 8] = value
        .try_into()
        .map_err(|_| StoreError::IndexCorrupt(IndexCorruption::LengthOverflow))?;
    Ok(u64::from_be_bytes(array))
}
