//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/src/file_store.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   把透明快照的逻辑 key 映射为独立目录中的真实普通文件，以整值临时文件、文件同步、
//!   临时回读、原子 rename 和目录同步实现 `SnapshotBlobStore`。
//!
//! 边界与不变量：
//!   文件名由完整 key 字节的无损十六进制编码生成；临时文件与正式文件同目录且按 key 固定命名，
//!   不截断 key，也不允许路径分隔符或 `..` 逃逸测试/存储根目录。
//!   正式文件只在临时文件写入、flush、`sync_all` 和精确回读均成功后原子替换；
//!   任何 rename 前失败都会尽力删除临时文件，rename 后的不确定结果交由 repository 稳定双读裁决。
//!   每个实例在打开期间通过根目录固定锁文件持有 OS 独占锁；第二打开者稳定返回 `StoreBusy`，
//!   进程终止时内核释放锁，后续打开者先取得锁再清理遗留临时文件。
//!
//! 失败与恢复：
//!   底层 I/O 错误带稳定类别与原始诊断向上返回；打开目录时清理遗留临时文件并同步目录。
//!   已提交的正式 manifest/content 文件损坏时不提供内存缓存或隐藏回退，由上层校验 fail closed。
//!
//! 已知风险：
//!   Windows 目录通过带 `FILE_FLAG_BACKUP_SEMANTICS` 的目录句柄执行 `FlushFileBuffers`；
//!   非 Unix/Windows 平台仍显式退化为成功，跨物理掉电仍由 WP8 实机验收。
//!
//! 最近修改：2026-12-22 23:43:13 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::{SnapshotBlobStore, SnapshotError, SnapshotErrorKind};
use fs4::{FileExt, TryLockError};
use std::collections::BTreeSet;
use std::ffi::OsString;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

const ACTIVE_FILE_PREFIX: &str = "sxb-key-";
const ACTIVE_FILE_SUFFIX: &str = ".bin";
const TEMPORARY_FILE_PREFIX: &str = "sxb-tmp-";
const TEMPORARY_FILE_SUFFIX: &str = ".tmp";
/// 存储根内固定单写者锁文件名；它是控制元数据，不属于快照物理 key。
pub const DISK_STORE_LOCK_FILE_NAME: &str = ".sxb-snapshot.lock";

/// 真实快照磁盘适配器依赖的最小文件系统操作端口。
///
/// 每一步均对应一次真实文件系统动作，测试包装器可以围绕标准库实现注入失败，
/// 同时保留临时文件、rename 目标、正式文件和目录项的真实落盘状态。
pub trait SnapshotFileSystem {
    /// 递归创建存储根目录，目录已经存在时成功。
    fn create_dir_all(&mut self, path: &Path) -> io::Result<()>;

    /// 枚举目录的直接子项名称，不递归。
    fn list_file_names(&mut self, path: &Path) -> io::Result<Vec<OsString>>;

    /// 创建或截断文件，完整写入字节并执行用户态 flush，但不承诺掉电持久化。
    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> io::Result<()>;

    /// 要求指定文件的内容已经同步到持久化介质。
    fn sync_file(&mut self, path: &Path) -> io::Result<()>;

    /// 读取文件的全部当前字节。
    fn read_file(&mut self, path: &Path) -> io::Result<Vec<u8>>;

    /// 在同一文件系统内原子替换目标路径。
    fn rename_replace(&mut self, from: &Path, to: &Path) -> io::Result<()>;

    /// 删除普通文件。
    fn remove_file(&mut self, path: &Path) -> io::Result<()>;

    /// 要求目录项变更同步到持久化介质；平台无法表达时明确退化为成功。
    fn sync_directory(&mut self, path: &Path) -> io::Result<()>;
}

/// 基于标准库文件 API 的真实快照文件系统实现。
///
/// 正式提交顺序为同目录临时文件写入、文件同步、临时文件精确回读、原子 rename
/// 和目录同步；适配器不维护跨调用内容缓存。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct StdSnapshotFileSystem;

impl SnapshotFileSystem for StdSnapshotFileSystem {
    fn create_dir_all(&mut self, path: &Path) -> io::Result<()> {
        fs::create_dir_all(path)
    }

    fn list_file_names(&mut self, path: &Path) -> io::Result<Vec<OsString>> {
        let mut names = Vec::new();
        for entry in fs::read_dir(path)? {
            names.push(entry?.file_name());
        }
        Ok(names)
    }

    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> io::Result<()> {
        let mut file = OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(path)?;
        file.write_all(bytes)?;
        file.flush()
    }

    fn sync_file(&mut self, path: &Path) -> io::Result<()> {
        OpenOptions::new().write(true).open(path)?.sync_all()
    }

    fn read_file(&mut self, path: &Path) -> io::Result<Vec<u8>> {
        fs::read(path)
    }

    fn rename_replace(&mut self, from: &Path, to: &Path) -> io::Result<()> {
        fs::rename(from, to)
    }

    fn remove_file(&mut self, path: &Path) -> io::Result<()> {
        fs::remove_file(path)
    }

    fn sync_directory(&mut self, path: &Path) -> io::Result<()> {
        sync_directory_impl(path)
    }
}

#[cfg(unix)]
fn sync_directory_impl(path: &Path) -> io::Result<()> {
    std::fs::File::open(path)?.sync_all()
}

/// 在 Windows 上打开目录句柄并刷新目录项元数据。
///
/// 标准库不能以写权限打开目录；这里必须使用带 `FILE_FLAG_BACKUP_SEMANTICS` 的 Win32
/// 句柄，并在成功或失败后都关闭。该函数只负责目录元数据同步，不替代文件内容 `sync_all`。
#[cfg(windows)]
#[allow(unsafe_code)]
fn sync_directory_impl(path: &Path) -> io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use std::ptr::null_mut;

    const GENERIC_WRITE: u32 = 0x4000_0000;
    const FILE_SHARE_READ: u32 = 0x0000_0001;
    const FILE_SHARE_WRITE: u32 = 0x0000_0002;
    const FILE_SHARE_DELETE: u32 = 0x0000_0004;
    const OPEN_EXISTING: u32 = 3;
    const FILE_FLAG_BACKUP_SEMANTICS: u32 = 0x0200_0000;

    #[link(name = "kernel32")]
    extern "system" {
        fn CreateFileW(
            file_name: *const u16,
            desired_access: u32,
            share_mode: u32,
            security_attributes: *mut std::ffi::c_void,
            creation_disposition: u32,
            flags_and_attributes: u32,
            template_file: *mut std::ffi::c_void,
        ) -> *mut std::ffi::c_void;
        fn FlushFileBuffers(file: *mut std::ffi::c_void) -> i32;
        fn CloseHandle(object: *mut std::ffi::c_void) -> i32;
    }

    let mut wide = path.as_os_str().encode_wide().collect::<Vec<u16>>();
    if wide.contains(&0) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "directory path contains an interior NUL",
        ));
    }
    wide.push(0);
    // 安全：路径缓冲区以 NUL 结尾并在调用期间存活；句柄必须显式关闭。
    let handle = unsafe {
        CreateFileW(
            wide.as_ptr(),
            GENERIC_WRITE,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
            null_mut(),
            OPEN_EXISTING,
            FILE_FLAG_BACKUP_SEMANTICS,
            null_mut(),
        )
    };
    if handle as isize == -1 {
        return Err(io::Error::last_os_error());
    }
    // 安全：`handle` 来自成功的 CreateFileW，且在本函数返回前关闭。
    let flush_result = unsafe { FlushFileBuffers(handle) };
    let flush_error = if flush_result == 0 {
        Some(io::Error::last_os_error())
    } else {
        None
    };
    // 安全：`handle` 只关闭一次；即使刷新失败也必须释放内核句柄。
    let close_result = unsafe { CloseHandle(handle) };
    let close_error = if close_result == 0 {
        Some(io::Error::last_os_error())
    } else {
        None
    };
    if let Some(error) = flush_error {
        return Err(error);
    }
    if let Some(error) = close_error {
        return Err(error);
    }
    Ok(())
}

#[cfg(not(any(unix, windows)))]
fn sync_directory_impl(_path: &Path) -> io::Result<()> {
    Ok(())
}

/// 将逻辑快照 key 无损映射到真实目录文件的 `SnapshotBlobStore` 实现。
///
/// 目录中只回收本适配器命名格式的遗留临时文件；正式文件由 repository 在 manifest
/// 稳定确认后按引用关系删除。每个实例独占持有根目录锁文件直到关闭；一个实例不缓存 key 内容，
/// 重新打开同一目录会直接读取磁盘。
pub struct DiskSnapshotStore<F = StdSnapshotFileSystem> {
    root: PathBuf,
    file_system: F,
    _writer_lock: WriterLock,
}

impl DiskSnapshotStore<StdSnapshotFileSystem> {
    /// 在真实目录上打开快照存储并清理遗留临时文件。
    pub fn open(root: impl Into<PathBuf>) -> Result<Self, SnapshotError> {
        Self::open_with_file_system(root, StdSnapshotFileSystem)
    }
}

impl<F> DiskSnapshotStore<F>
where
    F: SnapshotFileSystem,
{
    /// 使用调用方提供的文件系统端口打开真实目录并清理遗留临时文件。
    ///
    /// 该入口用于围绕真实标准库实现包装故障注入，不改变 key 映射和提交顺序。
    pub fn open_with_file_system(
        root: impl Into<PathBuf>,
        mut file_system: F,
    ) -> Result<Self, SnapshotError> {
        let root = root.into();
        file_system
            .create_dir_all(&root)
            .map_err(|failure| disk_error("create storage root", &root, failure))?;
        let writer_lock = WriterLock::acquire(&root.join(DISK_STORE_LOCK_FILE_NAME))?;
        let mut store = Self {
            root,
            file_system,
            _writer_lock: writer_lock,
        };
        store.initialize()?;
        Ok(store)
    }

    /// 返回真实存储根目录。
    #[must_use]
    pub fn root(&self) -> &Path {
        &self.root
    }

    /// 只读访问底层文件系统端口。
    #[must_use]
    pub const fn file_system(&self) -> &F {
        &self.file_system
    }

    /// 可变访问底层文件系统端口，供真实磁盘故障注入包装器配置单次故障。
    pub fn file_system_mut(&mut self) -> &mut F {
        &mut self.file_system
    }

    /// 返回逻辑 key 对应的正式文件绝对或相对路径。
    ///
    /// 完整 key 字节按小写十六进制编码，因此不同 key 不会映射到同一路径，
    /// 任意路径分隔符也不会逃逸存储根目录。
    #[must_use]
    pub fn path_for_key(&self, key: &str) -> PathBuf {
        self.root.join(active_file_name(key))
    }

    /// 返回逻辑 key 对应的固定临时文件路径。
    ///
    /// 固定命名使重复失败只复用同一临时文件，而不会按尝试次数累积临时文件。
    #[must_use]
    pub fn temporary_path_for_key(&self, key: &str) -> PathBuf {
        self.root.join(temporary_file_name(key))
    }

    fn initialize(&mut self) -> Result<(), SnapshotError> {
        let names = self
            .file_system
            .list_file_names(&self.root)
            .map_err(|failure| disk_error("list storage root", &self.root, failure))?;
        let mut removed_temporary = false;
        for name in names {
            if !is_temporary_file_name(&name) {
                continue;
            }
            let path = self.root.join(name);
            match self.file_system.remove_file(&path) {
                Ok(()) => removed_temporary = true,
                Err(failure) if failure.kind() == io::ErrorKind::NotFound => {}
                Err(failure) => {
                    return Err(disk_error("remove stale temporary file", &path, failure));
                }
            }
        }
        if removed_temporary {
            self.file_system
                .sync_directory(&self.root)
                .map_err(|failure| disk_error("sync storage root", &self.root, failure))?;
        }
        Ok(())
    }

    fn put_atomic(&mut self, key: &str, value: &[u8]) -> Result<(), String> {
        let final_path = self.path_for_key(key);
        let temporary_path = self.temporary_path_for_key(key);

        if let Err(failure) = self.file_system.write_file(&temporary_path, value) {
            let primary = io_failure("write temporary file", &temporary_path, &failure);
            return Err(self.cleanup_temporary_after_failure(&temporary_path, primary));
        }
        if let Err(failure) = self.file_system.sync_file(&temporary_path) {
            let primary = io_failure("sync temporary file", &temporary_path, &failure);
            return Err(self.cleanup_temporary_after_failure(&temporary_path, primary));
        }
        let observed = match self.file_system.read_file(&temporary_path) {
            Ok(bytes) => bytes,
            Err(failure) => {
                let primary = io_failure("read temporary file", &temporary_path, &failure);
                return Err(self.cleanup_temporary_after_failure(&temporary_path, primary));
            }
        };
        if observed.as_slice() != value {
            let primary = format!(
                "temporary readback mismatch at path {}: expected {} bytes, observed {} bytes",
                temporary_path.display(),
                value.len(),
                observed.len()
            );
            return Err(self.cleanup_temporary_after_failure(&temporary_path, primary));
        }
        if let Err(failure) = self
            .file_system
            .rename_replace(&temporary_path, &final_path)
        {
            let primary = io_failure("rename temporary file", &temporary_path, &failure);
            return Err(self.cleanup_temporary_after_failure(&temporary_path, primary));
        }
        self.file_system
            .sync_directory(&self.root)
            .map_err(|failure| io_failure("sync storage root", &self.root, &failure))
    }

    fn cleanup_temporary_after_failure(
        &mut self,
        temporary_path: &Path,
        primary: String,
    ) -> String {
        match self.file_system.remove_file(temporary_path) {
            Ok(()) => match self.file_system.sync_directory(&self.root) {
                Ok(()) => primary,
                Err(failure) => format!(
                    "{primary}; temporary cleanup directory sync failed: {}",
                    io_failure("sync storage root", &self.root, &failure)
                ),
            },
            Err(failure) if failure.kind() == io::ErrorKind::NotFound => primary,
            Err(failure) => format!(
                "{primary}; temporary cleanup failed: {}",
                io_failure("remove temporary file", temporary_path, &failure)
            ),
        }
    }
}

struct WriterLock {
    file: File,
}

impl WriterLock {
    fn acquire(path: &Path) -> Result<Self, SnapshotError> {
        let file = OpenOptions::new()
            .create(true)
            .truncate(false)
            .read(true)
            .write(true)
            .open(path)
            .map_err(|failure| disk_error("open snapshot writer lock", path, failure))?;
        match FileExt::try_lock(&file) {
            Ok(()) => Ok(Self { file }),
            Err(TryLockError::WouldBlock) => Err(SnapshotError::new(
                SnapshotErrorKind::StoreBusy,
                format!(
                    "snapshot store is already held by another exclusive opener: {}",
                    path.display()
                ),
            )),
            Err(TryLockError::Error(failure)) => {
                Err(disk_error("lock snapshot store", path, failure))
            }
        }
    }
}

impl Drop for WriterLock {
    fn drop(&mut self) {
        let _ = FileExt::unlock(&self.file);
    }
}

impl<F> SnapshotBlobStore for DiskSnapshotStore<F>
where
    F: SnapshotFileSystem,
{
    fn keys(&mut self) -> Result<Vec<String>, String> {
        let names = self
            .file_system
            .list_file_names(&self.root)
            .map_err(|failure| io_failure("list storage root", &self.root, &failure))?;
        let mut keys = BTreeSet::new();
        for name in names {
            let Some(name) = name.to_str() else {
                continue;
            };
            match decode_active_file_name(name) {
                Ok(Some(key)) => {
                    keys.insert(key);
                }
                Ok(None) => {}
                Err(diagnostic) => {
                    return Err(format!(
                        "invalid snapshot filename in {}: {diagnostic}",
                        self.root.display()
                    ));
                }
            }
        }
        Ok(keys.into_iter().collect())
    }

    fn get(&mut self, key: &str) -> Result<Option<Vec<u8>>, String> {
        let path = self.path_for_key(key);
        match self.file_system.read_file(&path) {
            Ok(bytes) => Ok(Some(bytes)),
            Err(failure) if failure.kind() == io::ErrorKind::NotFound => Ok(None),
            Err(failure) => Err(io_failure("read snapshot file", &path, &failure)),
        }
    }

    fn put(&mut self, key: &str, value: &[u8]) -> Result<(), String> {
        self.put_atomic(key, value)
    }

    fn remove(&mut self, key: &str) -> Result<(), String> {
        let path = self.path_for_key(key);
        match self.file_system.remove_file(&path) {
            Ok(()) => {}
            Err(failure) if failure.kind() == io::ErrorKind::NotFound => {}
            Err(failure) => {
                return Err(io_failure("remove snapshot file", &path, &failure));
            }
        }
        self.file_system
            .sync_directory(&self.root)
            .map_err(|failure| io_failure("sync storage root", &self.root, &failure))
    }
}

fn active_file_name(key: &str) -> String {
    format!(
        "{ACTIVE_FILE_PREFIX}{}{ACTIVE_FILE_SUFFIX}",
        encode_hex(key.as_bytes())
    )
}

fn temporary_file_name(key: &str) -> String {
    format!(
        "{TEMPORARY_FILE_PREFIX}{}{TEMPORARY_FILE_SUFFIX}",
        encode_hex(key.as_bytes())
    )
}

fn is_temporary_file_name(name: &OsString) -> bool {
    let Some(name) = name.to_str() else {
        return false;
    };
    name.starts_with(TEMPORARY_FILE_PREFIX) && name.ends_with(TEMPORARY_FILE_SUFFIX)
}

fn decode_active_file_name(name: &str) -> Result<Option<String>, String> {
    let encoded = name
        .strip_prefix(ACTIVE_FILE_PREFIX)
        .and_then(|remainder| remainder.strip_suffix(ACTIVE_FILE_SUFFIX));
    let Some(encoded) = encoded else {
        return Ok(None);
    };
    let bytes = decode_hex(encoded)
        .ok_or_else(|| format!("active filename is not canonical hexadecimal: {name}"))?;
    if encode_hex(&bytes) != encoded {
        return Err(format!(
            "active filename is not lowercase canonical hexadecimal: {name}"
        ));
    }
    let key = String::from_utf8(bytes)
        .map_err(|_| format!("active filename does not decode to UTF-8: {name}"))?;
    Ok(Some(key))
}

fn encode_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut encoded = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        let high = usize::from(byte >> 4);
        let low = usize::from(byte & 0x0f);
        if let (Some(high_digit), Some(low_digit)) = (HEX.get(high), HEX.get(low)) {
            encoded.push(char::from(*high_digit));
            encoded.push(char::from(*low_digit));
        }
    }
    encoded
}

fn decode_hex(value: &str) -> Option<Vec<u8>> {
    let bytes = value.as_bytes();
    if bytes.len() % 2 != 0 {
        return None;
    }
    let mut decoded = Vec::with_capacity(bytes.len() / 2);
    for pair in bytes.chunks_exact(2) {
        let high = hex_nibble(*pair.first()?)?;
        let low = hex_nibble(*pair.get(1)?)?;
        decoded.push((high << 4) | low);
    }
    Some(decoded)
}

const fn hex_nibble(byte: u8) -> Option<u8> {
    match byte {
        b'0' => Some(0),
        b'1' => Some(1),
        b'2' => Some(2),
        b'3' => Some(3),
        b'4' => Some(4),
        b'5' => Some(5),
        b'6' => Some(6),
        b'7' => Some(7),
        b'8' => Some(8),
        b'9' => Some(9),
        b'a' => Some(10),
        b'b' => Some(11),
        b'c' => Some(12),
        b'd' => Some(13),
        b'e' => Some(14),
        b'f' => Some(15),
        _ => None,
    }
}

fn disk_error(operation: &str, path: &Path, failure: io::Error) -> SnapshotError {
    SnapshotError::new(
        SnapshotErrorKind::StoreFailure,
        io_failure(operation, path, &failure),
    )
}

fn io_failure(operation: &str, path: &Path, failure: &io::Error) -> String {
    format!(
        "{operation} failed for path {}: {}: {failure}",
        path.display(),
        classify_io_error(failure)
    )
}

fn classify_io_error(failure: &io::Error) -> &'static str {
    match failure.kind() {
        io::ErrorKind::NotFound => "not-found",
        io::ErrorKind::PermissionDenied => "permission-denied",
        io::ErrorKind::ReadOnlyFilesystem => "read-only-filesystem",
        io::ErrorKind::StorageFull => "storage-full",
        io::ErrorKind::AlreadyExists => "already-exists",
        io::ErrorKind::InvalidInput => "invalid-input",
        _ => "other",
    }
}
