//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/src/lib.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   提供 WP2 透明快照 vNext 的版本化二进制 envelope、确定性 zstd 分块编码、稳定回读发布和只读恢复。
//!
//! 边界与不变量：
//!   只通过字节键值端口读写 manifest 与不可变 contents 块，不接入现有持久化、JNI、Java 或游戏 API。
//!
//! 失败与恢复：
//!   块必须先稳定回读，manifest 是唯一提交点；未确认的写入保留旧完整快照或已证明的新完整快照。
//!
//! 已知风险：
//!   存储端口必须保证单 key 整值原子替换与删除；跨进程并发写入和真实 PersistentData 行为未在本 crate 验证。
//!
//! 最近修改：2026-12-19 21:12:37 +08:00
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]

mod codec;
mod error;
mod repository;

pub use codec::{
    encode_snapshot, ChunkDescriptor, EncodedContentBlock, EncodedSnapshot, SnapshotLimits,
    SnapshotManifest, SnapshotOptions, CONTENT_KEY_PREFIX, DEFAULT_CHUNK_SIZE, MANIFEST_KEY,
    SNAPSHOT_SCHEMA_VERSION, ZSTD_COMPRESSION_LEVEL,
};
pub use error::{SnapshotError, SnapshotErrorKind};
pub use repository::{
    CleanupReport, MemorySnapshotStore, OpenedSnapshot, PublishedSnapshot, SnapshotBlobStore,
    SnapshotRepository,
};
