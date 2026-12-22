//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/tests/disk_fault_injection.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   在 Cargo 独立目标临时目录中通过真实文件验证磁盘快照适配器、manifest 原子提交、
//!   故障回滚、孤儿块回收、损坏拒绝和跨实例重开一致性。
//!
//! 边界与不变量：
//!   每个用例只操作独立测试根，包装器委托标准库文件系统完成真实写入、同步、rename、读取和删除；
//!   故障注入只改变指定一步的返回值或真实落盘内容，不把内存映射当作磁盘。
//!
//! 失败与恢复：
//!   内容块或 manifest 任一步失败后，重新打开只能得到完整旧快照或完整新快照；
//!   重复故障不得持续增加物理文件，已提交文件的截断与损坏必须 fail closed。
//!
//! 已知风险：
//!   本测试证明进程内真实文件系统路径与可注入故障恢复，不等价于掉电持久化或跨进程并发验收。
//!
//! 最近修改：2026-12-22 23:43:13 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::ffi::OsString;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};
use sxb_snapshot_vnext::{
    encode_snapshot, DiskSnapshotStore, SnapshotErrorKind, SnapshotFileSystem, SnapshotLimits,
    SnapshotOptions, SnapshotRepository, StdSnapshotFileSystem, DISK_STORE_LOCK_FILE_NAME,
    MANIFEST_KEY,
};

const CHUNK_SIZE: u32 = 64;
const STATE_LEN: usize = 768;

type TestResult<T> = Result<T, Box<dyn Error>>;

static NEXT_TEMP_ID: AtomicU64 = AtomicU64::new(1);

struct TestDirectory {
    path: PathBuf,
}

impl TestDirectory {
    fn new(label: &str) -> TestResult<Self> {
        let base = PathBuf::from(env!("CARGO_TARGET_TMPDIR"));
        fs::create_dir_all(&base)?;
        let clock = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |duration| duration.as_nanos());
        let id = NEXT_TEMP_ID.fetch_add(1, Ordering::Relaxed);
        let path = base.join(format!(
            "sxb-snapshot-vnext-{label}-{}-{clock}-{id}",
            std::process::id()
        ));
        fs::create_dir_all(&path)?;
        Ok(Self { path })
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TestDirectory {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

#[test]
fn standard_directory_sync_flushes_existing_and_rejects_missing() -> TestResult<()> {
    let directory = TestDirectory::new("directory-sync")?;
    let mut file_system = StdSnapshotFileSystem;
    file_system.sync_directory(directory.path())?;

    let missing = directory.path().join("missing");
    let error = match file_system.sync_directory(&missing) {
        Err(error) => error,
        Ok(()) => return Err("missing directory reported a successful sync".into()),
    };
    assert_eq!(error.kind(), io::ErrorKind::NotFound);
    Ok(())
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum FsOperation {
    Write,
    SyncFile,
    Read,
    Rename,
    Remove,
    SyncDirectory,
}

#[derive(Clone, Debug, Eq, PartialEq)]
enum FsEvent {
    CreateDirectory(PathBuf),
    List(PathBuf),
    Write(PathBuf),
    SyncFile(PathBuf),
    Read(PathBuf),
    Rename { from: PathBuf, to: PathBuf },
    Remove(PathBuf),
    SyncDirectory(PathBuf),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum FaultEffect {
    ErrorBefore(io::ErrorKind),
    PartialWriteThenError {
        keep_bytes: usize,
        kind: io::ErrorKind,
    },
    ErrorAfterApply(io::ErrorKind),
    TruncateAfterApply,
}

#[derive(Clone, Debug)]
struct FaultRule {
    operation: FsOperation,
    target_path: PathBuf,
    effect: FaultEffect,
    remaining: usize,
}

#[derive(Debug, Default)]
struct FaultFileSystem {
    inner: StdSnapshotFileSystem,
    rules: Vec<FaultRule>,
    events: Vec<FsEvent>,
}

impl FaultFileSystem {
    fn clear_events(&mut self) {
        self.events.clear();
    }

    fn events(&self) -> &[FsEvent] {
        &self.events
    }

    fn arm(
        &mut self,
        operation: FsOperation,
        target_path: &Path,
        effect: FaultEffect,
        remaining: usize,
    ) {
        self.rules.push(FaultRule {
            operation,
            target_path: target_path.to_path_buf(),
            effect,
            remaining,
        });
    }

    fn clear_rules(&mut self) {
        self.rules.clear();
    }

    fn take_rule(&mut self, operation: FsOperation, target_path: &Path) -> Option<FaultEffect> {
        let index = self.rules.iter().position(|rule| {
            rule.operation == operation && rule.target_path == target_path && rule.remaining > 0
        })?;
        let effect = self.rules.get(index)?.effect;
        let remaining = self.rules.get(index)?.remaining.saturating_sub(1);
        if remaining == 0 {
            self.rules.remove(index);
        } else if let Some(rule) = self.rules.get_mut(index) {
            rule.remaining = remaining;
        }
        Some(effect)
    }
}

impl SnapshotFileSystem for FaultFileSystem {
    fn create_dir_all(&mut self, path: &Path) -> io::Result<()> {
        self.events
            .push(FsEvent::CreateDirectory(path.to_path_buf()));
        self.inner.create_dir_all(path)
    }

    fn list_file_names(&mut self, path: &Path) -> io::Result<Vec<OsString>> {
        self.events.push(FsEvent::List(path.to_path_buf()));
        self.inner.list_file_names(path)
    }

    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> io::Result<()> {
        self.events.push(FsEvent::Write(path.to_path_buf()));
        match self.take_rule(FsOperation::Write, path) {
            None => self.inner.write_file(path, bytes),
            Some(FaultEffect::ErrorBefore(kind)) => Err(injected(FsOperation::Write, path, kind)),
            Some(FaultEffect::PartialWriteThenError { keep_bytes, kind }) => {
                let prefix = bytes.get(..keep_bytes).unwrap_or(bytes);
                self.inner.write_file(path, prefix)?;
                Err(injected(FsOperation::Write, path, kind))
            }
            Some(FaultEffect::ErrorAfterApply(kind)) => {
                self.inner.write_file(path, bytes)?;
                Err(injected(FsOperation::Write, path, kind))
            }
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported injected write effect",
            )),
        }
    }

    fn sync_file(&mut self, path: &Path) -> io::Result<()> {
        self.events.push(FsEvent::SyncFile(path.to_path_buf()));
        match self.take_rule(FsOperation::SyncFile, path) {
            None => self.inner.sync_file(path),
            Some(FaultEffect::ErrorBefore(kind)) => {
                Err(injected(FsOperation::SyncFile, path, kind))
            }
            Some(FaultEffect::ErrorAfterApply(kind)) => {
                self.inner.sync_file(path)?;
                Err(injected(FsOperation::SyncFile, path, kind))
            }
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported injected sync-file effect",
            )),
        }
    }

    fn read_file(&mut self, path: &Path) -> io::Result<Vec<u8>> {
        self.events.push(FsEvent::Read(path.to_path_buf()));
        match self.take_rule(FsOperation::Read, path) {
            None => self.inner.read_file(path),
            Some(FaultEffect::ErrorBefore(kind)) => Err(injected(FsOperation::Read, path, kind)),
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported injected read effect",
            )),
        }
    }

    fn rename_replace(&mut self, from: &Path, to: &Path) -> io::Result<()> {
        self.events.push(FsEvent::Rename {
            from: from.to_path_buf(),
            to: to.to_path_buf(),
        });
        match self.take_rule(FsOperation::Rename, to) {
            None => self.inner.rename_replace(from, to),
            Some(FaultEffect::ErrorBefore(kind)) => Err(injected(FsOperation::Rename, to, kind)),
            Some(FaultEffect::ErrorAfterApply(kind)) => {
                self.inner.rename_replace(from, to)?;
                Err(injected(FsOperation::Rename, to, kind))
            }
            Some(FaultEffect::TruncateAfterApply) => {
                self.inner.rename_replace(from, to)?;
                truncate_file_to_half(to)
            }
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported injected rename effect",
            )),
        }
    }

    fn remove_file(&mut self, path: &Path) -> io::Result<()> {
        self.events.push(FsEvent::Remove(path.to_path_buf()));
        match self.take_rule(FsOperation::Remove, path) {
            None => self.inner.remove_file(path),
            Some(FaultEffect::ErrorBefore(kind)) => Err(injected(FsOperation::Remove, path, kind)),
            Some(FaultEffect::ErrorAfterApply(kind)) => {
                self.inner.remove_file(path)?;
                Err(injected(FsOperation::Remove, path, kind))
            }
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported injected remove effect",
            )),
        }
    }

    fn sync_directory(&mut self, path: &Path) -> io::Result<()> {
        self.events.push(FsEvent::SyncDirectory(path.to_path_buf()));
        match self.take_rule(FsOperation::SyncDirectory, path) {
            None => self.inner.sync_directory(path),
            Some(FaultEffect::ErrorBefore(kind)) => {
                Err(injected(FsOperation::SyncDirectory, path, kind))
            }
            Some(FaultEffect::ErrorAfterApply(kind)) => {
                self.inner.sync_directory(path)?;
                Err(injected(FsOperation::SyncDirectory, path, kind))
            }
            Some(_) => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "unsupported injected directory-sync effect",
            )),
        }
    }
}

#[derive(Clone, Copy, Debug)]
enum ManifestFaultCase {
    TemporaryWritePartial,
    TemporarySync,
    TemporaryReadback,
    RenameBeforeApply,
    RenameAppliedThenError,
    RenameTruncatesTarget,
    ReadbackAfterRename,
}

impl ManifestFaultCase {
    const ALL: [Self; 7] = [
        Self::TemporaryWritePartial,
        Self::TemporarySync,
        Self::TemporaryReadback,
        Self::RenameBeforeApply,
        Self::RenameAppliedThenError,
        Self::RenameTruncatesTarget,
        Self::ReadbackAfterRename,
    ];

    const fn label(self) -> &'static str {
        match self {
            Self::TemporaryWritePartial => "temporary-write",
            Self::TemporarySync => "temporary-sync",
            Self::TemporaryReadback => "temporary-readback",
            Self::RenameBeforeApply => "rename-before",
            Self::RenameAppliedThenError => "rename-applied-error",
            Self::RenameTruncatesTarget => "rename-truncated",
            Self::ReadbackAfterRename => "readback-after-rename",
        }
    }

    const fn expects_new_snapshot(self) -> bool {
        matches!(self, Self::RenameAppliedThenError)
    }

    const fn expected_error_kind(self) -> Option<SnapshotErrorKind> {
        match self {
            Self::RenameAppliedThenError => None,
            Self::RenameTruncatesTarget => Some(SnapshotErrorKind::ReadbackMismatch),
            Self::TemporaryWritePartial
            | Self::TemporarySync
            | Self::TemporaryReadback
            | Self::RenameBeforeApply
            | Self::ReadbackAfterRename => Some(SnapshotErrorKind::StoreFailure),
        }
    }

    const fn expected_diagnostic(self) -> Option<&'static str> {
        match self {
            Self::TemporaryWritePartial => Some("storage-full"),
            Self::TemporarySync => Some("permission-denied"),
            Self::RenameBeforeApply => Some("already-exists"),
            Self::TemporaryReadback | Self::ReadbackAfterRename => Some("other"),
            Self::RenameAppliedThenError | Self::RenameTruncatesTarget => None,
        }
    }

    fn arm(self, file_system: &mut FaultFileSystem, temporary_path: &Path, final_path: &Path) {
        match self {
            Self::TemporaryWritePartial => file_system.arm(
                FsOperation::Write,
                temporary_path,
                FaultEffect::PartialWriteThenError {
                    keep_bytes: 9,
                    kind: io::ErrorKind::StorageFull,
                },
                1,
            ),
            Self::TemporarySync => file_system.arm(
                FsOperation::SyncFile,
                temporary_path,
                FaultEffect::ErrorBefore(io::ErrorKind::PermissionDenied),
                1,
            ),
            Self::TemporaryReadback => file_system.arm(
                FsOperation::Read,
                temporary_path,
                FaultEffect::ErrorBefore(io::ErrorKind::Other),
                1,
            ),
            Self::RenameBeforeApply => file_system.arm(
                FsOperation::Rename,
                final_path,
                FaultEffect::ErrorBefore(io::ErrorKind::AlreadyExists),
                1,
            ),
            Self::RenameAppliedThenError => file_system.arm(
                FsOperation::Rename,
                final_path,
                FaultEffect::ErrorAfterApply(io::ErrorKind::Other),
                1,
            ),
            Self::RenameTruncatesTarget => file_system.arm(
                FsOperation::Rename,
                final_path,
                FaultEffect::TruncateAfterApply,
                1,
            ),
            Self::ReadbackAfterRename => file_system.arm(
                FsOperation::Read,
                final_path,
                FaultEffect::ErrorBefore(io::ErrorKind::Other),
                1,
            ),
        }
    }
}

#[test]
fn disk_adapter_roundtrips_reclaims_old_blocks_and_reopens_from_disk() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("roundtrip")?;
    let root = temporary_directory.path().join("store");
    let state_a = state(b'a');
    let state_b = state(b'b');
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut first = DiskSnapshotStore::open_with_file_system(&root, FaultFileSystem::default())?;
    first.file_system_mut().clear_events();

    let published_a = SnapshotRepository::publish(&mut first, "build-a", &state_a, options)?;
    assert!(published_a.cleanup().is_complete());

    let manifest_temporary = first.temporary_path_for_key(MANIFEST_KEY);
    let manifest_path = first.path_for_key(MANIFEST_KEY);
    let expected_tail = [
        FsEvent::Write(manifest_temporary.clone()),
        FsEvent::SyncFile(manifest_temporary.clone()),
        FsEvent::Read(manifest_temporary.clone()),
        FsEvent::Rename {
            from: manifest_temporary.clone(),
            to: manifest_path.clone(),
        },
        FsEvent::SyncDirectory(root.clone()),
        FsEvent::Read(manifest_path.clone()),
        FsEvent::Read(manifest_path.clone()),
        FsEvent::List(root.clone()),
    ];
    let events = first.file_system().events();
    let tail_start = events
        .len()
        .checked_sub(expected_tail.len())
        .ok_or("manifest event sequence underflowed")?;
    assert_eq!(&events[tail_start..], expected_tail.as_slice());

    let old_keys: Vec<String> = published_a
        .manifest()
        .chunks()
        .iter()
        .map(|descriptor| descriptor.content_key())
        .collect();
    let expected_a_files = 1_usize
        .checked_add(published_a.manifest().chunk_count())
        .ok_or("snapshot file count overflowed")?;
    assert_eq!(physical_entry_count(&root)?, expected_a_files);
    drop(first);

    let mut reopened = DiskSnapshotStore::open(&root)?;
    assert_reopens_to(&mut reopened, &state_a, "build-a")?;

    let published_b = SnapshotRepository::publish(&mut reopened, "build-b", &state_b, options)?;
    assert!(published_b.cleanup().is_complete());
    let expected_b_files = 1_usize
        .checked_add(published_b.manifest().chunk_count())
        .ok_or("snapshot file count overflowed")?;
    assert_eq!(physical_entry_count(&root)?, expected_b_files);
    for key in &old_keys {
        assert!(!reopened.path_for_key(key).exists());
    }
    drop(reopened);

    let mut restarted = DiskSnapshotStore::open(&root)?;
    assert_reopens_to(&mut restarted, &state_b, "build-b")?;
    drop(restarted);

    assert_cleaned(temporary_directory)?;
    Ok(())
}

#[test]
fn content_write_and_readback_faults_preserve_old_snapshot_and_reclaim_orphans() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("content-faults")?;
    let root = temporary_directory.path().join("store");
    let state_a = state(b'a');
    let state_b = state(b'b');
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = DiskSnapshotStore::open_with_file_system(&root, FaultFileSystem::default())?;
    SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
    let baseline_entries = physical_entry_count(&root)?;

    let expected_b = encode_snapshot("build-b", &state_b, options)?;
    let first_new_key = expected_b
        .blocks()
        .first()
        .ok_or("expected new snapshot has no content block")?
        .key()
        .to_owned();
    let final_path = store.path_for_key(&first_new_key);
    let temporary_path = store.temporary_path_for_key(&first_new_key);

    for _ in 0..4 {
        store.file_system_mut().clear_rules();
        store.file_system_mut().arm(
            FsOperation::Write,
            &temporary_path,
            FaultEffect::PartialWriteThenError {
                keep_bytes: 7,
                kind: io::ErrorKind::StorageFull,
            },
            1,
        );
        let failure = SnapshotRepository::publish(&mut store, "build-b", &state_b, options)
            .err()
            .ok_or("injected content write failure unexpectedly published")?;

        assert_eq!(failure.kind(), SnapshotErrorKind::StoreFailure);
        assert!(failure.diagnostic().contains("storage-full"));
        assert!(failure.cleanup_report().is_complete());
        assert!(!temporary_path.exists());
        assert!(!final_path.exists());
        assert_eq!(physical_entry_count(&root)?, baseline_entries);
        assert_reopens_to(&mut store, &state_a, "build-a")?;
    }

    for _ in 0..4 {
        store.file_system_mut().clear_rules();
        store.file_system_mut().arm(
            FsOperation::Rename,
            &final_path,
            FaultEffect::TruncateAfterApply,
            1,
        );
        let failure = SnapshotRepository::publish(&mut store, "build-b", &state_b, options)
            .err()
            .ok_or("injected content readback failure unexpectedly published")?;

        assert_eq!(failure.kind(), SnapshotErrorKind::ReadbackMismatch);
        let cleanup = failure.cleanup_report();
        assert!(cleanup.is_complete());
        assert!(cleanup
            .removed_block_keys()
            .iter()
            .any(|key| key == &first_new_key));
        assert!(!final_path.exists());
        assert_eq!(physical_entry_count(&root)?, baseline_entries);
        assert_reopens_to(&mut store, &state_a, "build-a")?;
    }

    let published_b = SnapshotRepository::publish(&mut store, "build-b", &state_b, options)?;
    assert!(published_b.cleanup().is_complete());
    assert_eq!(
        physical_entry_count(&root)?,
        1_usize
            .checked_add(published_b.manifest().chunk_count())
            .ok_or("snapshot file count overflowed")?
    );
    assert_reopens_to(&mut store, &state_b, "build-b")?;
    drop(store);

    assert_cleaned(temporary_directory)?;
    Ok(())
}

#[test]
fn manifest_faults_leave_complete_old_or_new_snapshot_without_file_growth() -> TestResult<()> {
    let state_a = state(b'a');
    let state_b = state(b'b');
    let options = SnapshotOptions::new(CHUNK_SIZE);

    for case in ManifestFaultCase::ALL {
        let temporary_directory = TestDirectory::new(case.label())?;
        let root = temporary_directory.path().join("store");
        let mut store =
            DiskSnapshotStore::open_with_file_system(&root, FaultFileSystem::default())?;
        let published_a = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
        let mut expected_entries = 1_usize
            .checked_add(published_a.manifest().chunk_count())
            .ok_or("snapshot file count overflowed")?;
        assert_eq!(physical_entry_count(&root)?, expected_entries);

        let manifest_temporary = store.temporary_path_for_key(MANIFEST_KEY);
        let manifest_path = store.path_for_key(MANIFEST_KEY);
        let mut final_state = state_a.clone();
        let mut final_build = "build-a";

        for _ in 0..3 {
            store.file_system_mut().clear_rules();
            case.arm(store.file_system_mut(), &manifest_temporary, &manifest_path);
            let result = SnapshotRepository::publish(&mut store, "build-b", &state_b, options);

            if case.expects_new_snapshot() {
                let published_b =
                    result.map_err(|failure| format!("{}: {failure}", case.label()))?;
                assert!(published_b.cleanup().is_complete());
                expected_entries = 1_usize
                    .checked_add(published_b.manifest().chunk_count())
                    .ok_or("snapshot file count overflowed")?;
                assert_eq!(physical_entry_count(&root)?, expected_entries);
                assert_reopens_to(&mut store, &state_b, "build-b")?;
                final_state = state_b.clone();
                final_build = "build-b";
            } else {
                let failure = result
                    .err()
                    .ok_or_else(|| format!("{} unexpectedly published", case.label()))?;
                assert_eq!(
                    Some(failure.kind()),
                    case.expected_error_kind(),
                    "{}: {}",
                    case.label(),
                    failure.diagnostic()
                );
                if let Some(expected_diagnostic) = case.expected_diagnostic() {
                    assert!(
                        failure.diagnostic().contains(expected_diagnostic),
                        "{} diagnostic did not contain {expected_diagnostic}: {}",
                        case.label(),
                        failure.diagnostic()
                    );
                }
                assert!(
                    failure.cleanup_report().is_complete(),
                    "{} cleanup: {:?}",
                    case.label(),
                    failure.cleanup_report()
                );
                assert!(!manifest_temporary.exists());
                assert_eq!(physical_entry_count(&root)?, expected_entries);
                assert_reopens_to(&mut store, &state_a, "build-a")?;
                final_state = state_a.clone();
                final_build = "build-a";
            }
        }

        drop(store);
        let mut restarted = DiskSnapshotStore::open(&root)?;
        assert_reopens_to(&mut restarted, &final_state, final_build)?;
        drop(restarted);
        assert_eq!(physical_entry_count(&root)?, expected_entries);
        assert_cleaned(temporary_directory)?;
    }
    Ok(())
}

#[test]
fn failed_first_publish_removes_truncated_manifest_and_all_candidate_blocks() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("first-publish-failure")?;
    let root = temporary_directory.path().join("store");
    let state_a = state(b'a');
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = DiskSnapshotStore::open_with_file_system(&root, FaultFileSystem::default())?;
    let manifest_path = store.path_for_key(MANIFEST_KEY);
    let manifest_temporary = store.temporary_path_for_key(MANIFEST_KEY);
    store.file_system_mut().arm(
        FsOperation::Rename,
        &manifest_path,
        FaultEffect::TruncateAfterApply,
        1,
    );

    let failure = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)
        .err()
        .ok_or("truncated first manifest unexpectedly published")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::ReadbackMismatch);
    assert!(failure.cleanup_report().is_complete());
    assert!(!manifest_path.exists());
    assert!(!manifest_temporary.exists());
    assert_eq!(physical_entry_count(&root)?, 0);
    drop(store);

    let mut reopened = DiskSnapshotStore::open(&root)?;
    let failure = SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())
        .err()
        .ok_or("failed first publish left a reopenable manifest")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::MissingManifest);
    drop(reopened);
    assert_cleaned(temporary_directory)?;
    Ok(())
}

#[test]
fn truncated_candidate_files_are_rejected_while_old_authority_reopens() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("candidate-corruption")?;
    let state_a = state(b'a');
    let state_b = state(b'b');
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let expected_b = encode_snapshot("build-b", &state_b, options)?;
    let first_new_key = expected_b
        .blocks()
        .first()
        .ok_or("expected new snapshot has no content block")?
        .key()
        .to_owned();

    let content_root = temporary_directory.path().join("content");
    let mut content_store =
        DiskSnapshotStore::open_with_file_system(&content_root, FaultFileSystem::default())?;
    let published_a =
        SnapshotRepository::publish(&mut content_store, "build-a", &state_a, options)?;
    let original_manifest = published_a.manifest_bytes().to_vec();
    let content_path = content_store.path_for_key(&first_new_key);
    content_store.file_system_mut().arm(
        FsOperation::Rename,
        &content_path,
        FaultEffect::TruncateAfterApply,
        1,
    );
    let failure = SnapshotRepository::publish(&mut content_store, "build-b", &state_b, options)
        .err()
        .ok_or("truncated candidate content unexpectedly published")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::ReadbackMismatch);
    assert!(failure.cleanup_report().is_complete());
    assert!(!content_path.exists());
    assert_eq!(
        fs::read(content_store.path_for_key(MANIFEST_KEY))?,
        original_manifest
    );
    drop(content_store);
    let mut content_restarted = DiskSnapshotStore::open(&content_root)?;
    assert_reopens_to(&mut content_restarted, &state_a, "build-a")?;
    drop(content_restarted);

    let manifest_root = temporary_directory.path().join("manifest");
    let mut manifest_store =
        DiskSnapshotStore::open_with_file_system(&manifest_root, FaultFileSystem::default())?;
    let published_a =
        SnapshotRepository::publish(&mut manifest_store, "build-a", &state_a, options)?;
    let original_manifest = published_a.manifest_bytes().to_vec();
    let manifest_path = manifest_store.path_for_key(MANIFEST_KEY);
    let manifest_temporary = manifest_store.temporary_path_for_key(MANIFEST_KEY);
    manifest_store.file_system_mut().arm(
        FsOperation::Rename,
        &manifest_path,
        FaultEffect::TruncateAfterApply,
        1,
    );
    let failure = SnapshotRepository::publish(&mut manifest_store, "build-b", &state_b, options)
        .err()
        .ok_or("truncated candidate manifest unexpectedly published")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::ReadbackMismatch);
    assert!(failure.cleanup_report().is_complete());
    assert!(!manifest_temporary.exists());
    assert_eq!(fs::read(&manifest_path)?, original_manifest);
    drop(manifest_store);
    let mut manifest_restarted = DiskSnapshotStore::open(&manifest_root)?;
    assert_reopens_to(&mut manifest_restarted, &state_a, "build-a")?;
    drop(manifest_restarted);

    assert_cleaned(temporary_directory)?;
    Ok(())
}

#[test]
fn truncated_or_damaged_committed_disk_files_fail_closed() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("committed-corruption")?;
    let root = temporary_directory.path().join("store");
    let state_a = state(b'a');
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = DiskSnapshotStore::open(&root)?;
    let published = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
    let manifest_path = store.path_for_key(MANIFEST_KEY);
    let first_content_key = published
        .manifest()
        .chunks()
        .first()
        .ok_or("published snapshot has no content block")?
        .content_key();
    let content_path = store.path_for_key(&first_content_key);
    let manifest_bytes = fs::read(&manifest_path)?;
    let content_bytes = fs::read(&content_path)?;
    drop(store);

    truncate_file_to_half(&manifest_path)?;
    let mut reopened = DiskSnapshotStore::open(&root)?;
    let failure = SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())
        .err()
        .ok_or("truncated manifest unexpectedly reopened")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::Truncated);

    fs::write(&manifest_path, &manifest_bytes)?;
    assert_reopens_to(&mut reopened, &state_a, "build-a")?;
    let mut damaged_manifest = manifest_bytes.clone();
    let last_manifest_byte = damaged_manifest
        .last_mut()
        .ok_or("published manifest is empty")?;
    *last_manifest_byte ^= 0x01;
    fs::write(&manifest_path, damaged_manifest)?;
    let failure = SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())
        .err()
        .ok_or("damaged manifest unexpectedly reopened")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::ManifestHashMismatch);

    fs::write(&manifest_path, &manifest_bytes)?;
    truncate_file_to_half(&content_path)?;
    let failure = SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())
        .err()
        .ok_or("truncated content block unexpectedly reopened")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::Truncated);

    fs::write(&content_path, &content_bytes)?;
    let mut damaged_content = content_bytes.clone();
    let last_content_byte = damaged_content
        .last_mut()
        .ok_or("published content block is empty")?;
    *last_content_byte ^= 0x01;
    fs::write(&content_path, damaged_content)?;
    let failure = SnapshotRepository::reopen(&mut reopened, SnapshotLimits::default())
        .err()
        .ok_or("damaged content block unexpectedly reopened")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::ContentHashMismatch);

    fs::write(&content_path, &content_bytes)?;
    assert_reopens_to(&mut reopened, &state_a, "build-a")?;
    drop(reopened);
    assert_cleaned(temporary_directory)?;
    Ok(())
}

#[test]
fn repeated_cleanup_failures_reuse_one_temporary_file_and_reopen_removes_it() -> TestResult<()> {
    let temporary_directory = TestDirectory::new("temporary-cleanup")?;
    let root = temporary_directory.path().join("store");
    let state_a = state(b'a');
    let state_b = state(b'b');
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = DiskSnapshotStore::open_with_file_system(&root, FaultFileSystem::default())?;
    SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
    let baseline_entries = physical_entry_count(&root)?;

    let expected_b = encode_snapshot("build-b", &state_b, options)?;
    let first_new_key = expected_b
        .blocks()
        .first()
        .ok_or("expected new snapshot has no content block")?
        .key()
        .to_owned();
    let temporary_path = store.temporary_path_for_key(&first_new_key);

    for _ in 0..5 {
        store.file_system_mut().clear_rules();
        store.file_system_mut().arm(
            FsOperation::Write,
            &temporary_path,
            FaultEffect::PartialWriteThenError {
                keep_bytes: 11,
                kind: io::ErrorKind::StorageFull,
            },
            1,
        );
        store.file_system_mut().arm(
            FsOperation::Remove,
            &temporary_path,
            FaultEffect::ErrorBefore(io::ErrorKind::PermissionDenied),
            1,
        );
        let failure = SnapshotRepository::publish(&mut store, "build-b", &state_b, options)
            .err()
            .ok_or("injected temporary cleanup failure unexpectedly published")?;

        assert_eq!(failure.kind(), SnapshotErrorKind::StoreFailure);
        assert!(failure.diagnostic().contains("temporary cleanup failed"));
        assert!(temporary_path.exists());
        assert_eq!(
            physical_entry_count(&root)?,
            baseline_entries
                .checked_add(1)
                .ok_or("snapshot file count overflowed")?
        );
        assert_reopens_to(&mut store, &state_a, "build-a")?;
    }
    drop(store);

    let mut restarted = DiskSnapshotStore::open(&root)?;
    assert!(!temporary_path.exists());
    assert_eq!(physical_entry_count(&root)?, baseline_entries);
    assert_reopens_to(&mut restarted, &state_a, "build-a")?;
    let published_b = SnapshotRepository::publish(&mut restarted, "build-b", &state_b, options)?;
    assert!(published_b.cleanup().is_complete());
    assert!(!temporary_path.exists());
    assert_reopens_to(&mut restarted, &state_b, "build-b")?;
    drop(restarted);

    assert_cleaned(temporary_directory)?;
    Ok(())
}

fn state(byte: u8) -> Vec<u8> {
    vec![byte; STATE_LEN]
}

fn physical_entry_count(root: &Path) -> TestResult<usize> {
    let mut count = 0_usize;
    for entry in fs::read_dir(root)? {
        let entry = entry?;
        if entry.file_name().to_str() == Some(DISK_STORE_LOCK_FILE_NAME) {
            continue;
        }
        count = count
            .checked_add(1)
            .ok_or("physical entry count overflowed")?;
    }
    Ok(count)
}

fn assert_reopens_to<F>(
    store: &mut DiskSnapshotStore<F>,
    expected_payload: &[u8],
    expected_build: &str,
) -> TestResult<()>
where
    F: SnapshotFileSystem,
{
    let opened = SnapshotRepository::reopen(store, SnapshotLimits::default())?;
    assert_eq!(opened.payload(), expected_payload);
    assert_eq!(opened.manifest().core_build_id(), expected_build);
    Ok(())
}

fn truncate_file_to_half(path: &Path) -> io::Result<()> {
    let mut bytes = fs::read(path)?;
    let half = bytes.len().checked_div(2).unwrap_or(0);
    bytes.truncate(half);
    fs::write(path, bytes)
}

fn injected(operation: FsOperation, path: &Path, kind: io::ErrorKind) -> io::Error {
    io::Error::new(
        kind,
        format!("injected {operation:?} failure for {}", path.display()),
    )
}

fn assert_cleaned(directory: TestDirectory) -> TestResult<()> {
    let path = directory.path().to_path_buf();
    drop(directory);
    assert!(
        !path.exists(),
        "test directory was not cleaned: {}",
        path.display()
    );
    Ok(())
}
