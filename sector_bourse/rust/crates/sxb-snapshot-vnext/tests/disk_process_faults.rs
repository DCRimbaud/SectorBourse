//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/tests/disk_process_faults.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   通过独立子进程在真实临时目录中验证磁盘快照的进程退出、外部终止、候选损坏、
//!   重复孤儿回收以及同快照/不同快照并发发布时的单写者 fail-closed 语义。
//!
//! 边界与不变量：
//!   测试子进程由 Cargo 集成测试二进制启动，使用固定种子和独立协调目录；
//!   子进程在指定真实文件动作后自行退出、等待父进程终止，或持有真实 OS 锁等待竞争结果。
//!
//! 失败与恢复：
//!   所有子进程均由 RAII 守卫等待或终止，测试目录在断言后递归删除；
//!   提交前退出必须恢复完整旧快照，manifest 原子替换后退出必须恢复完整新快照。
//!
//! 已知风险：
//!   覆盖真实 OS 进程终止与文件系统可见状态，不证明整机掉电或 Windows 目录 fsync 持久化。
//!
//! 最近修改：2026-12-22 20:44:52 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, ExitStatus, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use sxb_snapshot_vnext::{
    DiskSnapshotStore, SnapshotErrorKind, SnapshotLimits, SnapshotOptions, SnapshotRepository,
    DISK_STORE_LOCK_FILE_NAME,
};

const CHUNK_SIZE: u32 = 64;
const STATE_LEN: usize = 1_024;
const PHASE_TIMEOUT: Duration = Duration::from_secs(20);

const EXIT_BEFORE_MANIFEST_WRITE: i32 = 41;
const EXIT_AFTER_MANIFEST_TEMP_SYNC: i32 = 42;
const EXIT_AFTER_CONTENT_RENAME: i32 = 43;
const EXIT_AFTER_TRUNCATED_CONTENT_TEMP: i32 = 44;
const EXIT_AFTER_TRUNCATED_CONTENT_RENAME: i32 = 45;
const EXIT_AFTER_MANIFEST_RENAME: i32 = 46;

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
            "sxb-snapshot-process-{label}-{}-{clock}-{id}",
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

struct ChildGuard {
    label: String,
    child: Option<Child>,
}

impl ChildGuard {
    fn spawn(command: &mut Command, label: &str) -> io::Result<Self> {
        let child = command
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .spawn()?;
        Ok(Self {
            label: label.to_owned(),
            child: Some(child),
        })
    }

    fn try_wait(&mut self) -> io::Result<Option<ExitStatus>> {
        let child = self.child.as_mut().ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::NotFound,
                format!("child {} was already reaped", self.label),
            )
        })?;
        child.try_wait()
    }

    fn wait_output(&mut self) -> io::Result<(ExitStatus, Vec<u8>)> {
        let child = self.child.take().ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::NotFound,
                format!("child {} was already reaped", self.label),
            )
        })?;
        let output = child.wait_with_output()?;
        Ok((output.status, output.stderr))
    }

    fn kill_and_wait(&mut self) -> io::Result<(ExitStatus, Vec<u8>)> {
        let mut child = self.child.take().ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::NotFound,
                format!("child {} was already reaped", self.label),
            )
        })?;
        let _ = child.kill();
        let output = child.wait_with_output()?;
        Ok((output.status, output.stderr))
    }
}

impl Drop for ChildGuard {
    fn drop(&mut self) {
        if let Some(mut child) = self.child.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
    }
}

#[derive(Clone, Copy)]
struct ExitCase {
    label: &'static str,
    mode: &'static str,
    exit_code: i32,
    expects_new_snapshot: bool,
    expects_cleanup_removed: bool,
}

const EXIT_CASES: [ExitCase; 6] = [
    ExitCase {
        label: "exit-before-manifest-write",
        mode: "exit-before-manifest-write",
        exit_code: EXIT_BEFORE_MANIFEST_WRITE,
        expects_new_snapshot: false,
        expects_cleanup_removed: true,
    },
    ExitCase {
        label: "truncate-content-temp-and-exit",
        mode: "truncate-content-temp-and-exit",
        exit_code: EXIT_AFTER_TRUNCATED_CONTENT_TEMP,
        expects_new_snapshot: false,
        expects_cleanup_removed: false,
    },
    ExitCase {
        label: "exit-after-manifest-temp-sync",
        mode: "exit-after-manifest-temp-sync",
        exit_code: EXIT_AFTER_MANIFEST_TEMP_SYNC,
        expects_new_snapshot: false,
        expects_cleanup_removed: true,
    },
    ExitCase {
        label: "exit-after-content-rename",
        mode: "exit-after-content-rename",
        exit_code: EXIT_AFTER_CONTENT_RENAME,
        expects_new_snapshot: false,
        expects_cleanup_removed: true,
    },
    ExitCase {
        label: "truncate-content-after-rename-and-exit",
        mode: "truncate-content-after-rename-and-exit",
        exit_code: EXIT_AFTER_TRUNCATED_CONTENT_RENAME,
        expects_new_snapshot: false,
        expects_cleanup_removed: true,
    },
    ExitCase {
        label: "exit-after-manifest-rename",
        mode: "exit-after-manifest-rename",
        exit_code: EXIT_AFTER_MANIFEST_RENAME,
        expects_new_snapshot: true,
        expects_cleanup_removed: true,
    },
];

#[derive(Clone, Copy)]
struct BarrierCase {
    label: &'static str,
    mode: &'static str,
    expects_new_snapshot: bool,
    expects_cleanup_removed: bool,
}

const BARRIER_CASES: [BarrierCase; 2] = [
    BarrierCase {
        label: "kill-after-content-rename",
        mode: "pause-after-content-rename",
        expects_new_snapshot: false,
        expects_cleanup_removed: true,
    },
    BarrierCase {
        label: "kill-after-manifest-rename",
        mode: "pause-after-manifest-rename",
        expects_new_snapshot: true,
        expects_cleanup_removed: true,
    },
];

#[test]
fn disk_store_rejects_second_opener_and_releases_lock_on_drop() -> TestResult<()> {
    let directory = TestDirectory::new("exclusive-open")?;
    let root = directory.path().join("store");
    let state_a = state(1);
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut first = DiskSnapshotStore::open(&root)?;
    let failure = DiskSnapshotStore::open(&root)
        .err()
        .ok_or("second opener unexpectedly acquired the same snapshot store")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::StoreBusy);
    assert!(failure.diagnostic().contains("exclusive opener"));

    let published = SnapshotRepository::publish(&mut first, "build-a", &state_a, options)?;
    assert!(published.cleanup().is_complete());
    let chunks = published.manifest().chunk_count();
    drop(first);

    let mut second = DiskSnapshotStore::open(&root)?;
    let opened = SnapshotRepository::reopen_and_reclaim_unreferenced(
        &mut second,
        SnapshotLimits::default(),
    )?;
    assert_eq!(opened.payload(), state_a.as_slice());
    assert_eq!(opened.manifest().core_build_id(), "build-a");
    assert!(opened.cleanup().is_complete());
    drop(opened);
    drop(second);
    assert_snapshot_layout(&root, chunks)?;
    assert_cleaned(directory)?;
    Ok(())
}

#[test]
fn child_process_exit_matrix_recovers_only_complete_old_or_new_snapshot() -> TestResult<()> {
    let state_a = state(1);
    let state_b = state(2);
    let options = SnapshotOptions::new(CHUNK_SIZE);

    for case in EXIT_CASES {
        let directory = TestDirectory::new(case.label)?;
        let root = directory.path().join("store");
        let coordination = directory.path().join("coordination");
        fs::create_dir_all(&coordination)?;
        let mut store = DiskSnapshotStore::open(&root)?;
        let baseline = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
        assert!(baseline.cleanup().is_complete());
        drop(store);

        let mut command = publish_command(&root, "build-b", 2, case.mode, &coordination, "worker");
        let mut child = ChildGuard::spawn(&mut command, case.label)?;
        let (status, stderr) = child.wait_output()?;
        assert_eq!(
            status.code(),
            Some(case.exit_code),
            "{}: stderr {}",
            case.label,
            String::from_utf8_lossy(&stderr)
        );

        let mut reopened_store = DiskSnapshotStore::open(&root)?;
        let opened = SnapshotRepository::reopen_and_reclaim_unreferenced(
            &mut reopened_store,
            SnapshotLimits::default(),
        )?;
        if case.expects_new_snapshot {
            assert_eq!(opened.manifest().core_build_id(), "build-b");
            assert_eq!(opened.payload(), state_b.as_slice());
        } else {
            assert_eq!(opened.manifest().core_build_id(), "build-a");
            assert_eq!(opened.payload(), state_a.as_slice());
        }
        assert!(opened.cleanup().is_complete(), "{}", case.label);
        assert_eq!(
            !opened.cleanup().removed_block_keys().is_empty(),
            case.expects_cleanup_removed,
            "{} cleanup {:?}",
            case.label,
            opened.cleanup()
        );
        let expected_chunks = opened.manifest().chunk_count();
        drop(opened);
        drop(reopened_store);
        assert_snapshot_layout(&root, expected_chunks)?;
        assert_cleaned(directory)?;
    }
    Ok(())
}

#[test]
fn parent_termination_at_observable_barriers_preserves_old_or_new_authority() -> TestResult<()> {
    let state_a = state(1);
    let state_b = state(2);
    let options = SnapshotOptions::new(CHUNK_SIZE);

    for case in BARRIER_CASES {
        let directory = TestDirectory::new(case.label)?;
        let root = directory.path().join("store");
        let coordination = directory.path().join("coordination");
        fs::create_dir_all(&coordination)?;
        let mut store = DiskSnapshotStore::open(&root)?;
        let baseline = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
        assert!(baseline.cleanup().is_complete());
        drop(store);

        let mut command = publish_command(&root, "build-b", 2, case.mode, &coordination, "worker");
        let mut child = ChildGuard::spawn(&mut command, case.label)?;
        let ready = coordination.join("worker.ready");
        wait_for_marker(&mut child, &ready, case.label)?;
        assert!(
            child.try_wait()?.is_none(),
            "{}: child exited instead of waiting at barrier",
            case.label
        );
        let (status, stderr) = child.kill_and_wait()?;
        assert!(
            !status.success(),
            "{}: killed child unexpectedly succeeded: {}",
            case.label,
            String::from_utf8_lossy(&stderr)
        );

        let mut reopened_store = DiskSnapshotStore::open(&root)?;
        let opened = SnapshotRepository::reopen_and_reclaim_unreferenced(
            &mut reopened_store,
            SnapshotLimits::default(),
        )?;
        if case.expects_new_snapshot {
            assert_eq!(opened.manifest().core_build_id(), "build-b");
            assert_eq!(opened.payload(), state_b.as_slice());
        } else {
            assert_eq!(opened.manifest().core_build_id(), "build-a");
            assert_eq!(opened.payload(), state_a.as_slice());
        }
        assert!(opened.cleanup().is_complete(), "{}", case.label);
        assert_eq!(
            !opened.cleanup().removed_block_keys().is_empty(),
            case.expects_cleanup_removed,
            "{} cleanup {:?}",
            case.label,
            opened.cleanup()
        );
        let expected_chunks = opened.manifest().chunk_count();
        drop(opened);
        drop(reopened_store);
        assert_snapshot_layout(&root, expected_chunks)?;
        assert_cleaned(directory)?;
    }
    Ok(())
}

#[test]
fn repeated_precommit_crashes_and_reopens_reclaim_all_orphans() -> TestResult<()> {
    let directory = TestDirectory::new("repeated-orphans")?;
    let root = directory.path().join("store");
    let coordination = directory.path().join("coordination");
    fs::create_dir_all(&coordination)?;
    let state_a = state(1);
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = DiskSnapshotStore::open(&root)?;
    let baseline = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
    let baseline_chunks = baseline.manifest().chunk_count();
    drop(store);

    for iteration in 0..10_usize {
        let seed = 100_u64
            .checked_add(u64::try_from(iteration)?)
            .ok_or("retry seed overflowed")?;
        let build = format!("build-retry-{iteration}");
        let mut command = publish_command(
            &root,
            &build,
            seed,
            "exit-after-content-rename",
            &coordination,
            "worker",
        );
        let mut child = ChildGuard::spawn(&mut command, "repeated-exit")?;
        let (status, stderr) = child.wait_output()?;
        assert_eq!(
            status.code(),
            Some(EXIT_AFTER_CONTENT_RENAME),
            "iteration {iteration}: {}",
            String::from_utf8_lossy(&stderr)
        );

        let mut reopened_store = DiskSnapshotStore::open(&root)?;
        let opened = SnapshotRepository::reopen_and_reclaim_unreferenced(
            &mut reopened_store,
            SnapshotLimits::default(),
        )?;
        assert_eq!(opened.manifest().core_build_id(), "build-a");
        assert_eq!(opened.payload(), state_a.as_slice());
        assert!(opened.cleanup().is_complete());
        assert!(
            !opened.cleanup().removed_block_keys().is_empty(),
            "iteration {iteration} did not reclaim its orphan"
        );
        drop(opened);
        drop(reopened_store);
        assert_snapshot_layout(&root, baseline_chunks)?;
    }
    assert_cleaned(directory)?;
    Ok(())
}

#[test]
fn concurrent_same_and_different_snapshot_publishers_select_exactly_one_writer() -> TestResult<()> {
    let state_a = state(1);
    let options = SnapshotOptions::new(CHUNK_SIZE);

    for different in [false, true] {
        let label = if different {
            "concurrent-different"
        } else {
            "concurrent-same"
        };
        let directory = TestDirectory::new(label)?;
        let root = directory.path().join("store");
        let coordination = directory.path().join("coordination");
        fs::create_dir_all(&coordination)?;
        let mut store = DiskSnapshotStore::open(&root)?;
        let baseline = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
        assert!(baseline.cleanup().is_complete());
        drop(store);

        let (build_a, seed_a, build_b, seed_b) = if different {
            ("race-build-a", 31_u64, "race-build-b", 32_u64)
        } else {
            ("race-build-shared", 31_u64, "race-build-shared", 31_u64)
        };
        let mut command_a = race_command(&root, build_a, seed_a, &coordination, "a");
        let mut command_b = race_command(&root, build_b, seed_b, &coordination, "b");
        let mut child_a = ChildGuard::spawn(&mut command_a, label)?;
        let mut child_b = ChildGuard::spawn(&mut command_b, label)?;
        fs::write(coordination.join("start"), b"start")?;

        wait_for_exclusive_holder(&coordination, &mut child_a, &mut child_b, label)?;
        fs::write(coordination.join("release"), b"release")?;

        let (status_a, stderr_a) = child_a.wait_output()?;
        let (status_b, stderr_b) = child_b.wait_output()?;
        assert!(
            status_a.success(),
            "{label}: child a failed: {}",
            String::from_utf8_lossy(&stderr_a)
        );
        assert!(
            status_b.success(),
            "{label}: child b failed: {}",
            String::from_utf8_lossy(&stderr_b)
        );

        let a_ok = coordination.join("a.ok").exists();
        let b_ok = coordination.join("b.ok").exists();
        assert!(
            a_ok ^ b_ok,
            "{label}: expected exactly one committed writer"
        );
        let (winner, loser, expected_build, expected_seed) = if a_ok {
            ("a", "b", build_a, seed_a)
        } else {
            ("b", "a", build_b, seed_b)
        };
        assert!(
            coordination.join(format!("{loser}.busy")).exists(),
            "{label}: losing writer was not rejected with StoreBusy"
        );
        assert!(
            !coordination.join("a.error").exists() && !coordination.join("b.error").exists(),
            "{label}: helper recorded an unexpected publish error"
        );

        let mut reopened_store = DiskSnapshotStore::open(&root)?;
        let opened = SnapshotRepository::reopen_and_reclaim_unreferenced(
            &mut reopened_store,
            SnapshotLimits::default(),
        )?;
        assert_eq!(opened.manifest().core_build_id(), expected_build);
        assert_eq!(opened.payload(), state(expected_seed).as_slice());
        assert!(opened.cleanup().is_complete());
        let expected_chunks = opened.manifest().chunk_count();
        drop(opened);
        drop(reopened_store);
        assert_snapshot_layout(&root, expected_chunks)?;
        assert!(
            !coordination.join(format!("{winner}.busy")).exists(),
            "{label}: winning writer also reported StoreBusy"
        );
        assert_cleaned(directory)?;
    }
    Ok(())
}

fn publish_command(
    root: &Path,
    build_id: &str,
    seed: u64,
    mode: &str,
    coordination: &Path,
    role: &str,
) -> Command {
    let mut command = Command::new(env!("CARGO_BIN_EXE_sxb-snapshot-process-helper"));
    command
        .arg("publish")
        .arg(root)
        .arg(build_id)
        .arg(seed.to_string())
        .arg(mode)
        .arg(coordination)
        .arg(role);
    command
}

fn race_command(
    root: &Path,
    build_id: &str,
    seed: u64,
    coordination: &Path,
    role: &str,
) -> Command {
    let mut command = Command::new(env!("CARGO_BIN_EXE_sxb-snapshot-process-helper"));
    command
        .arg("race")
        .arg(root)
        .arg(build_id)
        .arg(seed.to_string())
        .arg(coordination)
        .arg(role);
    command
}

fn wait_for_marker(child: &mut ChildGuard, marker: &Path, label: &str) -> TestResult<()> {
    let started = Instant::now();
    loop {
        if marker.exists() {
            return Ok(());
        }
        if let Some(status) = child.try_wait()? {
            return Err(format!(
                "{label}: child exited before marker {}: {status}",
                marker.display()
            )
            .into());
        }
        if started.elapsed() > PHASE_TIMEOUT {
            return Err(
                format!("{label}: timed out waiting for marker {}", marker.display()).into(),
            );
        }
        thread::sleep(Duration::from_millis(5));
    }
}

fn wait_for_exclusive_holder(
    coordination: &Path,
    child_a: &mut ChildGuard,
    child_b: &mut ChildGuard,
    label: &str,
) -> TestResult<()> {
    let started = Instant::now();
    loop {
        let a_holding = coordination.join("a.holding").exists();
        let b_holding = coordination.join("b.holding").exists();
        let a_busy = coordination.join("a.busy").exists();
        let b_busy = coordination.join("b.busy").exists();
        if (a_holding && b_busy && !b_holding && !a_busy)
            || (b_holding && a_busy && !a_holding && !b_busy)
        {
            return Ok(());
        }
        if coordination.join("a.error").exists() || coordination.join("b.error").exists() {
            let error = fs::read_to_string(coordination.join("a.error"))
                .or_else(|_| fs::read_to_string(coordination.join("b.error")))?;
            return Err(format!("{label}: helper reported publish error: {error}").into());
        }
        if let Some(status) = child_a.try_wait()? {
            if !status.success() {
                return Err(format!("{label}: child a exited early with {status}").into());
            }
        }
        if let Some(status) = child_b.try_wait()? {
            if !status.success() {
                return Err(format!("{label}: child b exited early with {status}").into());
            }
        }
        if started.elapsed() > PHASE_TIMEOUT {
            return Err(format!(
                "{label}: timed out waiting for one holder and one StoreBusy loser"
            )
            .into());
        }
        thread::sleep(Duration::from_millis(5));
    }
}

fn assert_snapshot_layout(root: &Path, expected_chunks: usize) -> TestResult<()> {
    let expected_entries = 1_usize
        .checked_add(expected_chunks)
        .ok_or("snapshot entry count overflowed")?;
    let mut snapshot_entries = 0_usize;
    let mut lock_entries = 0_usize;
    for entry in fs::read_dir(root)? {
        let name = entry?.file_name();
        if name.to_str() == Some(DISK_STORE_LOCK_FILE_NAME) {
            lock_entries = lock_entries
                .checked_add(1)
                .ok_or("lock entry count overflowed")?;
            continue;
        }
        let name = name
            .to_str()
            .ok_or("snapshot directory contains non-UTF-8 filename")?;
        assert!(
            name.starts_with("sxb-key-") && name.ends_with(".bin"),
            "unexpected snapshot artifact remained: {name}"
        );
        snapshot_entries = snapshot_entries
            .checked_add(1)
            .ok_or("snapshot entry count overflowed")?;
    }
    assert_eq!(
        lock_entries, 1,
        "expected one fixed writer lock metadata file"
    );
    assert_eq!(
        snapshot_entries, expected_entries,
        "snapshot physical key count drifted"
    );
    Ok(())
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

fn state(seed: u64) -> Vec<u8> {
    let mut state = seed ^ 0x9e37_79b9_7f4a_7c15;
    let mut payload = Vec::with_capacity(STATE_LEN);
    for _ in 0..STATE_LEN {
        state = state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut mixed = state;
        mixed = (mixed ^ (mixed >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        mixed = (mixed ^ (mixed >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        mixed ^= mixed >> 31;
        payload.push((mixed >> 32) as u8);
    }
    payload
}
