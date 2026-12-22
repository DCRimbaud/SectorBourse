//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/src/lib.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   默认提供单 key 不透明快照的版本化二进制 envelope 与稳定文本封装，
//!   并保留 manifest/content 分块编码、发布恢复与真实目录文件存储适配器。
//!
//! 边界与不变量：
//!   默认物理 key 固定为 `sector_bourse.save`；分块 repository 只显式使用，
//!   磁盘适配器只写调用方给定的独立目录，不接入现有持久化、JNI、Java 或游戏 API。
//!
//! 失败与恢复：
//!   块必须先稳定回读，manifest 是唯一提交点；未确认的写入保留旧完整快照或已证明的新完整快照；
//!   真实磁盘存储以根目录固定 OS 锁实行独占单写者语义，第二打开者稳定返回 `StoreBusy`。
//!
//! 已知风险：
//!   单 key 宿主写入仍必须保证整值替换；真实 PersistentData 行为未在本 crate 验证；
//!   Windows 目录同步通过 Win32 目录句柄刷新，真实掉电与跨文件系统语义仍留待 WP8 验收。
//!
//! 最近修改：2026-12-22 23:43:13 +08:00
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]

mod codec;
mod error;
mod file_store;
mod repository;
mod single_key;

pub use codec::{
    encode_snapshot, encode_snapshot_from_reader, encode_snapshot_stream, ChunkDescriptor,
    EncodedContentBlock, EncodedSnapshot, SnapshotLimits, SnapshotManifest, SnapshotOptions,
    SnapshotStreamSink, CONTENT_KEY_PREFIX, DEFAULT_CHUNK_SIZE, MANIFEST_KEY,
    SNAPSHOT_SCHEMA_VERSION, ZSTD_COMPRESSION_LEVEL,
};
pub use error::{CleanupReport, SnapshotError, SnapshotErrorKind};
pub use file_store::{
    DiskSnapshotStore, SnapshotFileSystem, StdSnapshotFileSystem, DISK_STORE_LOCK_FILE_NAME,
};
pub use repository::{
    MemorySnapshotStore, OpenedSnapshot, PublishedSnapshot, SnapshotBlobStore, SnapshotRepository,
};
pub use single_key::{
    decode_single_key_snapshot, decode_single_key_snapshot_text,
    decode_single_key_snapshot_text_with_limits, decode_single_key_snapshot_to,
    decode_single_key_snapshot_to_with_limits, decode_single_key_snapshot_with_limits,
    encode_single_key_snapshot, encode_single_key_snapshot_from_reader,
    encode_single_key_snapshot_from_reader_with_limits, encode_single_key_snapshot_string,
    encode_single_key_snapshot_string_with_limits, encode_single_key_snapshot_with_limits,
    DecodedSingleKeySnapshot, EncodedSingleKeySnapshot, SingleKeySnapshotLimits,
    SingleKeySnapshotMetadata, SINGLE_KEY_SCHEMA_VERSION, SINGLE_KEY_SNAPSHOT_KEY,
    SINGLE_KEY_TEXT_PREFIX, SINGLE_KEY_ZSTD_COMPRESSION_LEVEL, SINGLE_KEY_ZSTD_WINDOW_LOG,
};
