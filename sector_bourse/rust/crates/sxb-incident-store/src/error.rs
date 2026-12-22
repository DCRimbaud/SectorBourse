//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/src/error.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   定义 incident 存储端口、索引解析、包校验和发布/轮转恢复使用的稳定错误类别。
//!
//! 边界与不变量：
//!   错误不包含 incident 包文本；文件系统错误保留操作阶段、路径、类别和原始 OS 错误码，
//!   使缺索引冲突、磁盘满、只读、写入、rename、目录同步和轮转删除都能直接分支处理。
//!
//! 失败语义：
//!   每个错误只描述一次已发生的主失败；存储层不会为了报告错误再次写入文件系统。
//!
//! 最近修改：2026-12-22 18:43:19 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::fs::{FsError, FsErrorKind};
use std::error::Error;
use std::fmt::{Display, Formatter};
use std::path::PathBuf;
use sxb_incident::IncidentCodecError;

/// 存储层公开操作阶段，用于定位注入失败发生在提交点之前还是之后。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum StoreOperation {
    /// 创建存储根目录。
    CreateRoot,
    /// 枚举存储根目录。
    ListRoot,
    /// 写入包临时文件。
    WriteTempPackage,
    /// 同步包临时文件。
    SyncTempPackage,
    /// 回读包临时文件。
    ReadTempPackage,
    /// rename 包临时文件到最终不可变文件名。
    RenamePackage,
    /// 同步包 rename 后的根目录。
    SyncPackageDirectory,
    /// 回读 rename 后的包文件。
    ReadPublishedPackage,
    /// 写入索引临时文件。
    WriteTempIndex,
    /// 同步索引临时文件。
    SyncTempIndex,
    /// 回读索引临时文件。
    ReadTempIndex,
    /// rename 索引临时文件到唯一提交点。
    RenameIndex,
    /// 同步索引 rename 后的根目录。
    SyncIndexDirectory,
    /// 回读 rename 后的索引文件。
    ReadPublishedIndex,
    /// 恢复时读取已提交索引。
    ReadIndex,
    /// 读取索引引用的包文件。
    ReadReferencedPackage,
    /// 恢复时删除临时文件。
    CleanupTemporaryFile,
    /// 恢复时删除未被索引引用的包文件。
    CleanupOrphanedPackage,
    /// 删除恢复产物后同步根目录。
    SyncRecoveryDirectory,
    /// 轮转删除后同步根目录。
    SyncCleanupDirectory,
}

impl Display for StoreOperation {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self {
            Self::CreateRoot => "create-root",
            Self::ListRoot => "list-root",
            Self::WriteTempPackage => "write-temp-package",
            Self::SyncTempPackage => "sync-temp-package",
            Self::ReadTempPackage => "read-temp-package",
            Self::RenamePackage => "rename-package",
            Self::SyncPackageDirectory => "sync-package-directory",
            Self::ReadPublishedPackage => "read-published-package",
            Self::WriteTempIndex => "write-temp-index",
            Self::SyncTempIndex => "sync-temp-index",
            Self::ReadTempIndex => "read-temp-index",
            Self::RenameIndex => "rename-index",
            Self::SyncIndexDirectory => "sync-index-directory",
            Self::ReadPublishedIndex => "read-published-index",
            Self::ReadIndex => "read-index",
            Self::ReadReferencedPackage => "read-referenced-package",
            Self::CleanupTemporaryFile => "cleanup-temporary-file",
            Self::CleanupOrphanedPackage => "cleanup-orphaned-package",
            Self::SyncRecoveryDirectory => "sync-recovery-directory",
            Self::SyncCleanupDirectory => "sync-cleanup-directory",
        })
    }
}

/// 稳定回读失败所处阶段。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ReadbackStage {
    /// 临时文件同步后的回读。
    Temporary,
    /// rename 到最终文件名后的回读。
    Published,
}

impl Display for ReadbackStage {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self {
            Self::Temporary => "temporary",
            Self::Published => "published",
        })
    }
}

/// 索引二进制结构损坏的稳定原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum IndexCorruption {
    /// 索引 magic 不是 `SXBINIDX`。
    InvalidMagic,
    /// 索引版本不受当前读取器支持。
    UnsupportedVersion(u16),
    /// 索引短于固定头与尾校验和。
    LengthTooShort {
        /// 最小合法长度。
        minimum: usize,
        /// 实际长度。
        actual: usize,
    },
    /// 索引长度计算溢出。
    LengthOverflow,
    /// 索引长度与条目数不一致。
    LengthMismatch {
        /// 由头与条目数推导的长度。
        expected: usize,
        /// 实际输入长度。
        actual: usize,
    },
    /// 索引尾 SHA-256 与内容不一致。
    ChecksumMismatch,
    /// 索引条目数超过当前存储配额或二进制计数范围。
    InvalidEntryCount {
        /// 索引声明条目数。
        count: u64,
    },
    /// 包序号为 0，违反从 1 开始的稳定序号契约。
    ZeroSequence,
    /// 索引条目不是严格递增序号。
    NonIncreasingSequence {
        /// 前一条序号。
        previous: u64,
        /// 当前不递增序号。
        current: u64,
    },
    /// 索引声明的包长度超出 `sxb-incident` 的单包物理边界。
    PackageLengthOutOfRange {
        /// 对应包序号。
        sequence: u64,
        /// 索引声明的包字节数。
        package_bytes: u64,
    },
    /// 索引条目总字节数溢出。
    TotalBytesOverflow,
    /// 现有索引总字节数超过当前存储配额。
    TotalBytesExceedPolicy {
        /// 索引声明的总字节数。
        total_bytes: u64,
        /// 当前字节配额。
        max_bytes: u64,
    },
}

impl Display for IndexCorruption {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidMagic => formatter.write_str("incident index magic is invalid"),
            Self::UnsupportedVersion(version) => {
                write!(formatter, "unsupported incident index version {version}")
            }
            Self::LengthTooShort { minimum, actual } => write!(
                formatter,
                "incident index is too short: expected at least {minimum}, got {actual}"
            ),
            Self::LengthOverflow => formatter.write_str("incident index length overflowed"),
            Self::LengthMismatch { expected, actual } => write!(
                formatter,
                "incident index length mismatch: expected {expected}, got {actual}"
            ),
            Self::ChecksumMismatch => formatter.write_str("incident index checksum mismatch"),
            Self::InvalidEntryCount { count } => {
                write!(formatter, "invalid incident index entry count {count}")
            }
            Self::ZeroSequence => formatter.write_str("incident index contains sequence zero"),
            Self::NonIncreasingSequence { previous, current } => write!(
                formatter,
                "incident index sequence {current} does not follow {previous}"
            ),
            Self::PackageLengthOutOfRange {
                sequence,
                package_bytes,
            } => write!(
                formatter,
                "incident index sequence {sequence} has invalid package length {package_bytes}"
            ),
            Self::TotalBytesOverflow => {
                formatter.write_str("incident index total package bytes overflowed")
            }
            Self::TotalBytesExceedPolicy {
                total_bytes,
                max_bytes,
            } => write!(
                formatter,
                "stored incident bytes {total_bytes} exceed quota {max_bytes}"
            ),
        }
    }
}

/// incident 存储层稳定错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum StoreError {
    /// 存储根路径为空。
    InvalidRoot,
    /// 数量或字节配额为 0，或数量无法由索引格式表示。
    InvalidPolicy {
        /// 请求的文件数量配额。
        max_files: usize,
        /// 请求的字节配额。
        max_bytes: u64,
    },
    /// 发布前离线校验拒绝 incident 包。
    InvalidPackage(IncidentCodecError),
    /// 合法 incident 包大于整个存储字节配额，不能截断保存。
    PackageExceedsQuota {
        /// 包字节数。
        package_bytes: u64,
        /// 配置的诊断字节配额。
        max_bytes: u64,
    },
    /// 序号已达到 `u64::MAX`，不能继续递增。
    SequenceExhausted,
    /// 索引候选无法由当前索引二进制格式计数。
    IndexEncodeOverflow,
    /// 文件系统端口返回失败。
    FileSystem {
        /// 发生失败的存储阶段。
        operation: StoreOperation,
        /// 相关路径。
        path: PathBuf,
        /// 端口返回的稳定文件系统错误。
        source: FsError,
    },
    /// 临时或最终文件回读字节与写入值不一致。
    ReadbackMismatch {
        /// 回读阶段。
        stage: ReadbackStage,
        /// 回读路径。
        path: PathBuf,
        /// 期望字节数。
        expected_len: usize,
        /// 实际字节数。
        actual_len: usize,
    },
    /// 已提交索引结构或摘要无效。
    IndexCorrupt(IndexCorruption),
    /// 索引缺失但目录中仍存在派生包文件，无法区分未提交孤儿与已提交数据丢失。
    IndexMissingWithPackages {
        /// 目录中发现的派生包文件数量。
        package_files: usize,
    },
    /// 索引引用的包文件缺失。
    ReferencedPackageMissing {
        /// 缺失包的序号。
        sequence: u64,
        /// 期望路径。
        path: PathBuf,
    },
    /// 索引引用的包文件大小与索引不一致。
    ReferencedPackageSizeMismatch {
        /// 包序号。
        sequence: u64,
        /// 包路径。
        path: PathBuf,
        /// 索引期望字节数。
        expected: u64,
        /// 实际字节数。
        actual: u64,
    },
    /// 索引引用的包文件完整 SHA-256 与索引不一致。
    ReferencedPackageDigestMismatch {
        /// 包序号。
        sequence: u64,
        /// 包路径。
        path: PathBuf,
    },
    /// 索引引用的包通过摘要检查，但被 `sxb-incident` 离线校验拒绝。
    ReferencedPackageInvalid {
        /// 包序号。
        sequence: u64,
        /// 包路径。
        path: PathBuf,
        /// incident codec 的稳定拒绝原因。
        source: IncidentCodecError,
    },
    /// 已知存储文件名对应的不是普通文件。
    UnexpectedArtifactKind {
        /// 冲突路径。
        path: PathBuf,
    },
    /// 轮转后的旧包删除失败；索引已经提交，恢复会继续清理。
    RotationDeleteFailed {
        /// 待删除路径。
        path: PathBuf,
        /// 端口返回的稳定删除错误。
        source: FsError,
    },
    /// 请求读取的序号不在当前索引中。
    StoredIncidentNotFound(u64),
}

impl StoreError {
    /// 返回主文件系统错误类别；非文件系统错误返回 `None`。
    #[must_use]
    pub const fn fs_error_kind(&self) -> Option<FsErrorKind> {
        match self {
            Self::FileSystem { source, .. } | Self::RotationDeleteFailed { source, .. } => {
                Some(source.kind())
            }
            _ => None,
        }
    }
}

impl Display for StoreError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidRoot => formatter.write_str("incident store root must not be empty"),
            Self::InvalidPolicy {
                max_files,
                max_bytes,
            } => write!(
                formatter,
                "incident store policy is invalid: max_files={max_files}, max_bytes={max_bytes}"
            ),
            Self::InvalidPackage(error) => write!(formatter, "invalid incident package: {error}"),
            Self::PackageExceedsQuota {
                package_bytes,
                max_bytes,
            } => write!(
                formatter,
                "incident package size {package_bytes} exceeds store quota {max_bytes}"
            ),
            Self::SequenceExhausted => {
                formatter.write_str("incident package sequence is exhausted")
            }
            Self::IndexEncodeOverflow => {
                formatter.write_str("incident index entry count cannot be encoded")
            }
            Self::FileSystem {
                operation,
                path,
                source,
            } => write!(
                formatter,
                "{operation} failed at {}: {source}",
                path.display()
            ),
            Self::ReadbackMismatch {
                stage,
                path,
                expected_len,
                actual_len,
            } => write!(
                formatter,
                "{stage} readback mismatch at {}: expected {expected_len} bytes, got {actual_len}",
                path.display()
            ),
            Self::IndexCorrupt(reason) => write!(formatter, "incident index is corrupt: {reason}"),
            Self::IndexMissingWithPackages { package_files } => write!(
                formatter,
                "incident index is missing while {package_files} derived package files remain"
            ),
            Self::ReferencedPackageMissing { sequence, path } => write!(
                formatter,
                "referenced incident package {sequence} is missing at {}",
                path.display()
            ),
            Self::ReferencedPackageSizeMismatch {
                sequence,
                path,
                expected,
                actual,
            } => write!(
                formatter,
                "referenced incident package {sequence} at {} has {actual} bytes, expected {expected}",
                path.display()
            ),
            Self::ReferencedPackageDigestMismatch { sequence, path } => write!(
                formatter,
                "referenced incident package {sequence} at {} has a different SHA-256",
                path.display()
            ),
            Self::ReferencedPackageInvalid {
                sequence,
                path,
                source,
            } => write!(
                formatter,
                "referenced incident package {sequence} at {} is invalid: {source}",
                path.display()
            ),
            Self::UnexpectedArtifactKind { path } => write!(
                formatter,
                "incident store artifact is not a regular file: {}",
                path.display()
            ),
            Self::RotationDeleteFailed { path, source } => write!(
                formatter,
                "rotation failed to delete {} after index commit: {source}",
                path.display()
            ),
            Self::StoredIncidentNotFound(sequence) => {
                write!(formatter, "stored incident package {sequence} was not found")
            }
        }
    }
}

impl Error for StoreError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::InvalidPackage(error) | Self::ReferencedPackageInvalid { source: error, .. } => {
                Some(error)
            }
            Self::FileSystem { source, .. } | Self::RotationDeleteFailed { source, .. } => {
                Some(source)
            }
            _ => None,
        }
    }
}
