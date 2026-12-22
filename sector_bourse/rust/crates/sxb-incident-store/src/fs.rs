//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/src/fs.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   定义 incident 存储核心依赖的最小文件系统端口，以及供生产诊断 owner 注入的标准库适配器。
//!
//! 边界与不变量：
//!   端口把写入、文件同步、回读、原子替换、删除和目录同步拆成独立可注入步骤；
//!   真实适配器不使用额外协议库，也不接触生产存档或游戏目录；生产路径由
//!   `sxb-application` 会话 owner 解析并注入专用诊断目录。
//!
//! 失败语义：
//!   所有标准库 I/O 错误映射为稳定 `FsErrorKind` 并保留原始 OS 错误码；
//!   Windows 标准库不能可移植地打开目录执行 fsync，因此目录同步在该平台显式退化为成功。
//!
//! 已知风险：
//!   Windows 退化依赖 NTFS 元数据日志，不能替代目标文件系统上的真实掉电持久性证据。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::ffi::OsString;
use std::fmt::{Display, Formatter};
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::Path;

/// 文件系统错误稳定类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum FsErrorKind {
    /// 目标不存在。
    NotFound,
    /// 权限不足。
    PermissionDenied,
    /// 文件系统或介质只读。
    ReadOnlyFilesystem,
    /// 磁盘或配额已满。
    DiskFull,
    /// 目标已经存在且操作不允许覆盖。
    AlreadyExists,
    /// 输入或路径无效。
    InvalidInput,
    /// 其他未分类 I/O 失败。
    Other,
}

impl Display for FsErrorKind {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self {
            Self::NotFound => "not-found",
            Self::PermissionDenied => "permission-denied",
            Self::ReadOnlyFilesystem => "read-only-filesystem",
            Self::DiskFull => "disk-full",
            Self::AlreadyExists => "already-exists",
            Self::InvalidInput => "invalid-input",
            Self::Other => "other",
        })
    }
}

/// 文件系统端口返回的稳定错误，可选保留平台原始错误码。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct FsError {
    kind: FsErrorKind,
    raw_os_error: Option<i32>,
}

impl FsError {
    /// 构造只含稳定类别的文件系统错误。
    #[must_use]
    pub const fn new(kind: FsErrorKind) -> Self {
        Self {
            kind,
            raw_os_error: None,
        }
    }

    /// 构造带平台原始错误码的文件系统错误。
    #[must_use]
    pub const fn with_raw_os_error(kind: FsErrorKind, raw_os_error: Option<i32>) -> Self {
        Self { kind, raw_os_error }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn kind(self) -> FsErrorKind {
        self.kind
    }

    /// 返回平台原始错误码。
    #[must_use]
    pub const fn raw_os_error(self) -> Option<i32> {
        self.raw_os_error
    }
}

impl Display for FsError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}", self.kind)?;
        if let Some(code) = self.raw_os_error {
            write!(formatter, " (os error {code})")?;
        }
        Ok(())
    }
}

impl Error for FsError {}

/// 目录项类型。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum FsEntryKind {
    /// 普通文件。
    File,
    /// 目录。
    Directory,
    /// 符号链接或其他特殊项。
    Other,
}

/// 目录枚举返回的只读元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DirectoryEntry {
    name: OsString,
    kind: FsEntryKind,
    len: u64,
}

impl DirectoryEntry {
    /// 构造目录项元数据。
    #[must_use]
    pub const fn new(name: OsString, kind: FsEntryKind, len: u64) -> Self {
        Self { name, kind, len }
    }

    /// 返回单级文件名。
    #[must_use]
    pub fn name(&self) -> &OsString {
        &self.name
    }

    /// 返回目录项类型。
    #[must_use]
    pub const fn kind(&self) -> FsEntryKind {
        self.kind
    }

    /// 返回文件字节长度；目录和特殊项的长度不参与存储判定。
    #[must_use]
    pub const fn byte_len(&self) -> u64 {
        self.len
    }
}

/// incident 存储依赖的注入式文件系统端口。
///
/// 端口刻意暴露独立同步、回读、rename 与删除步骤，测试可在每个提交步骤注入故障；
/// 实现必须把每次 `write_file` 当作创建或截断后完整写入，并在 `sync_file` 才要求持久化。
pub trait FileSystem {
    /// 递归创建目录，目录已存在时成功。
    fn create_dir_all(&mut self, path: &Path) -> Result<(), FsError>;

    /// 枚举目录中的直接子项。
    fn list_directory(&mut self, path: &Path) -> Result<Vec<DirectoryEntry>, FsError>;

    /// 创建或截断文件并写入完整字节，不在本步骤承诺持久化。
    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> Result<(), FsError>;

    /// 要求此前写入的文件内容持久化。
    fn sync_file(&mut self, path: &Path) -> Result<(), FsError>;

    /// 读取文件全部字节。
    fn read_file(&mut self, path: &Path) -> Result<Vec<u8>, FsError>;

    /// 以覆盖目标的方式原子替换 rename 文件。
    fn rename_replace(&mut self, from: &Path, to: &Path) -> Result<(), FsError>;

    /// 删除普通文件。
    fn remove_file(&mut self, path: &Path) -> Result<(), FsError>;

    /// 要求目录项变更持久化。
    fn sync_directory(&mut self, path: &Path) -> Result<(), FsError>;
}

/// 基于标准库的真实文件系统适配器。
///
/// 不解析宿主路径、不创建或清理目录；由生产诊断 owner 注入专用诊断目录，
/// 测试可使用独立临时目录验证真实系统调用。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct StdFileSystem;

impl FileSystem for StdFileSystem {
    fn create_dir_all(&mut self, path: &Path) -> Result<(), FsError> {
        fs::create_dir_all(path).map_err(map_io_error)
    }

    fn list_directory(&mut self, path: &Path) -> Result<Vec<DirectoryEntry>, FsError> {
        let entries = fs::read_dir(path).map_err(map_io_error)?;
        let mut output = Vec::new();
        for entry in entries {
            let entry = entry.map_err(map_io_error)?;
            let file_type = entry.file_type().map_err(map_io_error)?;
            let kind = if file_type.is_file() {
                FsEntryKind::File
            } else if file_type.is_dir() {
                FsEntryKind::Directory
            } else {
                FsEntryKind::Other
            };
            let metadata = entry.metadata().map_err(map_io_error)?;
            output.push(DirectoryEntry::new(entry.file_name(), kind, metadata.len()));
        }
        Ok(output)
    }

    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> Result<(), FsError> {
        let mut file = OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(path)
            .map_err(map_io_error)?;
        file.write_all(bytes).map_err(map_io_error)?;
        file.flush().map_err(map_io_error)
    }

    fn sync_file(&mut self, path: &Path) -> Result<(), FsError> {
        OpenOptions::new()
            .write(true)
            .open(path)
            .and_then(|file| file.sync_all())
            .map_err(map_io_error)
    }

    fn read_file(&mut self, path: &Path) -> Result<Vec<u8>, FsError> {
        fs::read(path).map_err(map_io_error)
    }

    fn rename_replace(&mut self, from: &Path, to: &Path) -> Result<(), FsError> {
        fs::rename(from, to).map_err(map_io_error)
    }

    fn remove_file(&mut self, path: &Path) -> Result<(), FsError> {
        fs::remove_file(path).map_err(map_io_error)
    }

    fn sync_directory(&mut self, path: &Path) -> Result<(), FsError> {
        sync_directory_impl(path).map_err(map_io_error)
    }
}

#[cfg(unix)]
fn sync_directory_impl(path: &Path) -> io::Result<()> {
    use std::fs::File;

    File::open(path)?.sync_all()
}

#[cfg(not(unix))]
fn sync_directory_impl(_path: &Path) -> io::Result<()> {
    // 标准库没有可移植的 Windows 目录句柄 fsync；端口调用保持可观测，实际持久性依赖 NTFS。
    Ok(())
}

fn map_io_error(error: io::Error) -> FsError {
    let raw_os_error = error.raw_os_error();
    let kind = match error.kind() {
        io::ErrorKind::NotFound => FsErrorKind::NotFound,
        io::ErrorKind::PermissionDenied => FsErrorKind::PermissionDenied,
        io::ErrorKind::ReadOnlyFilesystem => FsErrorKind::ReadOnlyFilesystem,
        io::ErrorKind::StorageFull => FsErrorKind::DiskFull,
        io::ErrorKind::AlreadyExists => FsErrorKind::AlreadyExists,
        io::ErrorKind::InvalidInput => FsErrorKind::InvalidInput,
        _ => classify_raw_os_error(raw_os_error),
    };
    FsError::with_raw_os_error(kind, raw_os_error)
}

fn classify_raw_os_error(raw_os_error: Option<i32>) -> FsErrorKind {
    match raw_os_error {
        Some(19 | 30) => FsErrorKind::ReadOnlyFilesystem,
        Some(28 | 39 | 112) => FsErrorKind::DiskFull,
        _ => FsErrorKind::Other,
    }
}
