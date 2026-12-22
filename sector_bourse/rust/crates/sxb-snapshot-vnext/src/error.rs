//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/src/error.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   定义透明快照编码、稳定回读、提交和恢复共用的稳定错误类别、诊断载体与清理报告。
//!
//! 边界与不变量：
//!   错误只描述当前失败和已尝试的块清理结果，不携带存储句柄、游戏对象或可重试副作用。
//!
//! 失败与恢复：
//!   同一损坏输入必须返回稳定类别；诊断文本只辅助定位，清理报告记录尽力删除的新写孤儿块。
//!
//! 最近修改：2026-12-22 20:44:52 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fmt::{Display, Formatter};

/// 透明快照失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum SnapshotErrorKind {
    /// 单 key 二进制 envelope 的 magic、固定字段或结构无效。
    InvalidSingleKeySnapshot,
    /// 单 key 稳定文本的版本前缀或 Base64 编码无效。
    InvalidSnapshotText,
    /// envelope 使用了当前版本不允许的非规范编码。
    NonCanonicalEncoding,
    /// 单 key envelope 外层 SHA-256 不匹配。
    EnvelopeHashMismatch,
    /// 单 key 压缩载荷 SHA-256 不匹配。
    CompressedHashMismatch,
    /// `coreBuildId` 不是限定长度内的可见 ASCII。
    InvalidCoreBuildId,
    /// 编码选项或解码上限自身无效。
    InvalidLimits,
    /// 声明长度、块数、块尺寸或累计长度超过调用方资源配置或协议容量。
    LimitExceeded,
    /// manifest 或 content 块版本不受支持。
    UnsupportedVersion,
    /// 压缩算法标识或参数不受支持。
    UnsupportedCompression,
    /// 二进制 envelope 头部或块头结构无效。
    InvalidManifest,
    /// 二进制输入在声明的完整长度之前结束。
    Truncated,
    /// 二进制输入在完整 envelope 之后仍有字节。
    TrailingBytes,
    /// manifest 自身校验和不匹配。
    ManifestHashMismatch,
    /// manifest 声明与块大小、数量或累计长度不一致。
    InvalidDeclaration,
    /// manifest 中出现重复块索引或重复块摘要。
    DuplicateChunk,
    /// 已存在的内容寻址块与预期不可变字节不一致。
    ContentCollision,
    /// contents 块字节的 SHA-256 与 manifest 描述符不一致。
    ContentHashMismatch,
    /// content 块头的 magic、版本、索引、长度或布局无效。
    InvalidContentBlock,
    /// manifest 引用的 contents 块不存在。
    MissingChunk,
    /// 连续两次读取同一 key 得到不同结果。
    UnstableReadback,
    /// 稳定回读结果与写入或回滚目标不一致。
    ReadbackMismatch,
    /// 底层键值存储返回错误。
    StoreFailure,
    /// 同一真实存储根已被另一个打开者持有独占锁。
    StoreBusy,
    /// 流式编码从 `Read` 来源读取状态字节失败。
    SourceReadFailed,
    /// 流式编码写出目标或恢复目标写入失败。
    TargetWriteFailed,
    /// 当前存储中没有 manifest。
    MissingManifest,
    /// 成熟 zstd 编码器拒绝当前输入。
    CompressionFailed,
    /// 成熟 zstd 解码器拒绝块内容或输出超过声明长度。
    DecompressionFailed,
    /// 解压后的块累计长度与 envelope 声明不一致。
    PayloadLengthMismatch,
    /// 重建出的状态字节 SHA-256 与 envelope 声明不一致。
    StateHashMismatch,
    /// 提交或回滚后既不能证明旧 manifest，也不能证明新 manifest。
    RecoveryRequired,
}

/// 发布失败前或提交后执行的不可变块清理结果。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CleanupReport {
    removed_block_keys: Vec<String>,
    failures: Vec<String>,
}

impl CleanupReport {
    /// 返回已删除的无引用块 key。
    #[must_use]
    pub fn removed_block_keys(&self) -> &[String] {
        &self.removed_block_keys
    }

    /// 返回枚举或删除失败的诊断文本。
    #[must_use]
    pub fn failures(&self) -> &[String] {
        &self.failures
    }

    /// 判断本次需要删除的块是否已经全部回收。
    #[must_use]
    pub fn is_complete(&self) -> bool {
        self.failures.is_empty()
    }

    pub(crate) fn record_removed(&mut self, key: String) {
        self.removed_block_keys.push(key);
    }

    pub(crate) fn record_failure(&mut self, diagnostic: String) {
        self.failures.push(diagnostic);
    }

    pub(crate) fn merge(&mut self, other: Self) {
        self.removed_block_keys.extend(other.removed_block_keys);
        self.failures.extend(other.failures);
    }
}

/// 带稳定类别、有界诊断文本和清理结果的快照错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SnapshotError {
    kind: SnapshotErrorKind,
    diagnostic: String,
    cleanup_report: CleanupReport,
}

impl SnapshotError {
    pub(crate) fn new(kind: SnapshotErrorKind, diagnostic: impl Into<String>) -> Self {
        Self {
            kind,
            diagnostic: diagnostic.into(),
            cleanup_report: CleanupReport::default(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn kind(&self) -> SnapshotErrorKind {
        self.kind
    }

    /// 返回辅助诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }

    /// 返回失败前尽力清理新写孤儿块的逐项结果。
    #[must_use]
    pub const fn cleanup_report(&self) -> &CleanupReport {
        &self.cleanup_report
    }

    pub(crate) fn with_cleanup_report(mut self, report: CleanupReport) -> Self {
        self.cleanup_report.merge(report);
        self
    }
}

impl Display for SnapshotError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?}: {}", self.kind, self.diagnostic)
    }
}

impl Error for SnapshotError {}
