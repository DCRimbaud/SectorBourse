//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/src/lib.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   提供独立 incident 诊断包持久化核心，通过注入的文件系统端口完成原子发布、恢复、
//!   数量/字节配额轮转和离线校验。
//!
//! 边界与不变量：
//!   包文件发布后才提交索引；索引提交后才更新内存记录；固定容量只限制诊断历史配额，
//!   不截断任何 incident 包；索引缺失但仍有派生包文件时保留现场并 fail closed；失败路径不写
//!   递归诊断，也不把清理失败覆盖到主错误上。
//!   生产由 `sxb-application` 会话 owner 经 ABI144–147 组合并注入文件系统端口；
//!   本 crate 不直接访问游戏、宿主或正式存档。
//!
//! 失败语义：
//!   写入、同步、回读、rename、目录同步、删除、磁盘满、只读、坏包、索引损坏和引用缺失
//!   都返回稳定错误；调用方只能观察到完整的旧/新记录集合或明确的恢复失败。
//!
//! 已知风险：
//!   标准库适配器在 Windows 上没有可移植目录 fsync，目录同步返回成功但仅依赖 NTFS 元数据
//!   日志；真实 Power-loss 持久性仍需在目标文件系统和宿主环境验证。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]
#![forbid(unsafe_code)]

mod error;
mod fs;
mod index;
mod store;

pub use error::{IndexCorruption, ReadbackStage, StoreError, StoreOperation};
pub use fs::{DirectoryEntry, FileSystem, FsEntryKind, FsError, FsErrorKind, StdFileSystem};
pub use index::StoredIncident;
pub use store::{IncidentStore, PublishSummary, RecoveryReport, StorePolicy};
