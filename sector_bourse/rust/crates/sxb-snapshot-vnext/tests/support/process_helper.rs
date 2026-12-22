//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/tests/support/process_helper.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   作为集成测试启动的真实独立进程，在真实临时目录上执行快照发布、提交点退出、
//!   可观察屏障暂停等待终止，以及多进程同时打开同一存储根的单写者竞争。
//!
//! 边界与不变量：
//!   所有文件操作均委托标准库真实文件系统；退出模式在指定真实文件动作完成后直接终止进程，
//!   暂停模式只通过协调目录报告屏障位置，由父进程决定何时终止，不修改存储根内其它文件。
//!
//! 失败与恢复：
//!   子进程异常返回非零退出码并在标准错误输出诊断；进程终止由操作系统关闭其文件句柄并释放锁，
//!   不执行 Rust Drop 或内存清理，从而验证父进程面对的剩余磁盘现场。
//!
//! 已知风险：
//!   只验证进程终止和文件系统可见状态，不模拟整机掉电、磁盘控制器缓存丢失或 Windows 目录 fsync。
//!
//! 最近修改：2026-12-22 20:44:52 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::env;
use std::error::Error;
use std::ffi::OsString;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process;
use std::thread;
use std::time::Duration;
use sxb_snapshot_vnext::{
    DiskSnapshotStore, SnapshotErrorKind, SnapshotFileSystem, SnapshotOptions, SnapshotRepository,
    StdSnapshotFileSystem, MANIFEST_KEY,
};

const CHUNK_SIZE: u32 = 64;
const STATE_LEN: usize = 1_024;

const EXIT_BEFORE_MANIFEST_WRITE: i32 = 41;
const EXIT_AFTER_MANIFEST_TEMP_SYNC: i32 = 42;
const EXIT_AFTER_CONTENT_RENAME: i32 = 43;
const EXIT_AFTER_TRUNCATED_CONTENT_TEMP: i32 = 44;
const EXIT_AFTER_TRUNCATED_CONTENT_RENAME: i32 = 45;
const EXIT_AFTER_MANIFEST_RENAME: i32 = 46;

type HelperResult<T> = Result<T, Box<dyn Error>>;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum PublishMode {
    Normal,
    ExitBeforeManifestWrite,
    TruncateContentTemporaryAndExit,
    ExitAfterManifestTemporarySync,
    ExitAfterContentRename,
    TruncateContentAfterRenameAndExit,
    ExitAfterManifestRename,
    PauseAfterContentRename,
    PauseAfterManifestRename,
}

impl PublishMode {
    fn parse(value: &str) -> io::Result<Self> {
        match value {
            "normal" => Ok(Self::Normal),
            "exit-before-manifest-write" => Ok(Self::ExitBeforeManifestWrite),
            "truncate-content-temp-and-exit" => Ok(Self::TruncateContentTemporaryAndExit),
            "exit-after-manifest-temp-sync" => Ok(Self::ExitAfterManifestTemporarySync),
            "exit-after-content-rename" => Ok(Self::ExitAfterContentRename),
            "truncate-content-after-rename-and-exit" => Ok(Self::TruncateContentAfterRenameAndExit),
            "exit-after-manifest-rename" => Ok(Self::ExitAfterManifestRename),
            "pause-after-content-rename" => Ok(Self::PauseAfterContentRename),
            "pause-after-manifest-rename" => Ok(Self::PauseAfterManifestRename),
            other => Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                format!("unknown publish mode: {other}"),
            )),
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum HookEvent {
    BeforeManifestWrite,
    AfterContentTemporaryWrite,
    AfterManifestTemporarySync,
    AfterContentRename,
    AfterManifestRename,
}

struct Hook {
    mode: PublishMode,
    manifest_temporary: PathBuf,
    manifest_path: PathBuf,
    coordination_directory: PathBuf,
    role: String,
}

#[derive(Default)]
struct HookFileSystem {
    inner: StdSnapshotFileSystem,
    hook: Option<Hook>,
    triggered: bool,
}

impl HookFileSystem {
    fn new() -> Self {
        Self::default()
    }

    fn arm(
        &mut self,
        mode: PublishMode,
        manifest_temporary: PathBuf,
        manifest_path: PathBuf,
        coordination_directory: PathBuf,
        role: String,
    ) {
        self.triggered = false;
        self.hook = if mode == PublishMode::Normal {
            None
        } else {
            Some(Hook {
                mode,
                manifest_temporary,
                manifest_path,
                coordination_directory,
                role,
            })
        };
    }

    fn take_action(&mut self, event: HookEvent, path: &Path) -> Option<PublishMode> {
        if self.triggered {
            return None;
        }
        let hook = self.hook.as_ref()?;
        let is_manifest_temporary = path == hook.manifest_temporary;
        let is_manifest = path == hook.manifest_path;
        let matches = match event {
            HookEvent::BeforeManifestWrite => {
                hook.mode == PublishMode::ExitBeforeManifestWrite && is_manifest_temporary
            }
            HookEvent::AfterContentTemporaryWrite => {
                hook.mode == PublishMode::TruncateContentTemporaryAndExit && !is_manifest_temporary
            }
            HookEvent::AfterManifestTemporarySync => {
                hook.mode == PublishMode::ExitAfterManifestTemporarySync && is_manifest_temporary
            }
            HookEvent::AfterContentRename => {
                matches!(
                    hook.mode,
                    PublishMode::ExitAfterContentRename
                        | PublishMode::TruncateContentAfterRenameAndExit
                        | PublishMode::PauseAfterContentRename
                ) && !is_manifest
            }
            HookEvent::AfterManifestRename => {
                matches!(
                    hook.mode,
                    PublishMode::ExitAfterManifestRename | PublishMode::PauseAfterManifestRename
                ) && is_manifest
            }
        };
        if !matches {
            return None;
        }
        self.triggered = true;
        Some(hook.mode)
    }

    fn finish_action(&self, mode: PublishMode, path: &Path) -> io::Result<()> {
        match mode {
            PublishMode::ExitBeforeManifestWrite => process::exit(EXIT_BEFORE_MANIFEST_WRITE),
            PublishMode::TruncateContentTemporaryAndExit => {
                truncate_half(path)?;
                process::exit(EXIT_AFTER_TRUNCATED_CONTENT_TEMP)
            }
            PublishMode::ExitAfterManifestTemporarySync => {
                process::exit(EXIT_AFTER_MANIFEST_TEMP_SYNC)
            }
            PublishMode::ExitAfterContentRename => process::exit(EXIT_AFTER_CONTENT_RENAME),
            PublishMode::TruncateContentAfterRenameAndExit => {
                truncate_half(path)?;
                process::exit(EXIT_AFTER_TRUNCATED_CONTENT_RENAME)
            }
            PublishMode::ExitAfterManifestRename => process::exit(EXIT_AFTER_MANIFEST_RENAME),
            PublishMode::PauseAfterContentRename | PublishMode::PauseAfterManifestRename => {
                let hook = self
                    .hook
                    .as_ref()
                    .ok_or_else(|| io::Error::other("pause hook configuration is missing"))?;
                fs::write(
                    hook.coordination_directory
                        .join(format!("{}.ready", hook.role)),
                    b"ready",
                )?;
                wait_forever()
            }
            PublishMode::Normal => Ok(()),
        }
    }
}

impl SnapshotFileSystem for HookFileSystem {
    fn create_dir_all(&mut self, path: &Path) -> io::Result<()> {
        self.inner.create_dir_all(path)
    }

    fn list_file_names(&mut self, path: &Path) -> io::Result<Vec<OsString>> {
        self.inner.list_file_names(path)
    }

    fn write_file(&mut self, path: &Path, bytes: &[u8]) -> io::Result<()> {
        if let Some(mode) = self.take_action(HookEvent::BeforeManifestWrite, path) {
            self.finish_action(mode, path)?;
        }
        self.inner.write_file(path, bytes)?;
        if let Some(mode) = self.take_action(HookEvent::AfterContentTemporaryWrite, path) {
            self.finish_action(mode, path)?;
        }
        Ok(())
    }

    fn sync_file(&mut self, path: &Path) -> io::Result<()> {
        self.inner.sync_file(path)?;
        if let Some(mode) = self.take_action(HookEvent::AfterManifestTemporarySync, path) {
            self.finish_action(mode, path)?;
        }
        Ok(())
    }

    fn read_file(&mut self, path: &Path) -> io::Result<Vec<u8>> {
        self.inner.read_file(path)
    }

    fn rename_replace(&mut self, from: &Path, to: &Path) -> io::Result<()> {
        self.inner.rename_replace(from, to)?;
        let is_manifest = match self.hook.as_ref() {
            Some(hook) => to == hook.manifest_path,
            None => false,
        };
        let event = if is_manifest {
            HookEvent::AfterManifestRename
        } else {
            HookEvent::AfterContentRename
        };
        if let Some(mode) = self.take_action(event, to) {
            self.finish_action(mode, to)?;
        }
        Ok(())
    }

    fn remove_file(&mut self, path: &Path) -> io::Result<()> {
        self.inner.remove_file(path)
    }

    fn sync_directory(&mut self, path: &Path) -> io::Result<()> {
        self.inner.sync_directory(path)
    }
}

fn main() {
    if let Err(failure) = run() {
        eprintln!("sxb-snapshot-process-helper: {failure}");
        process::exit(64);
    }
}

fn run() -> HelperResult<()> {
    let arguments: Vec<String> = env::args().skip(1).collect();
    let (command, rest) = arguments
        .split_first()
        .ok_or_else(|| usage_error("missing command"))?;
    match command.as_str() {
        "publish" => run_publish(rest),
        "race" => run_race(rest),
        other => Err(usage_error(&format!("unknown command: {other}")).into()),
    }
}

fn run_publish(arguments: &[String]) -> HelperResult<()> {
    let root = PathBuf::from(required_argument(arguments, 0, "root")?);
    let build_id = required_argument(arguments, 1, "build id")?;
    let seed = required_argument(arguments, 2, "payload seed")?.parse::<u64>()?;
    let mode = PublishMode::parse(required_argument(arguments, 3, "publish mode")?)?;
    let coordination_directory =
        PathBuf::from(required_argument(arguments, 4, "coordination directory")?);
    let role = required_argument(arguments, 5, "role")?.to_owned();
    let payload = deterministic_state(seed);
    let mut store = DiskSnapshotStore::open_with_file_system(&root, HookFileSystem::new())?;
    let manifest_temporary = store.temporary_path_for_key(MANIFEST_KEY);
    let manifest_path = store.path_for_key(MANIFEST_KEY);
    store.file_system_mut().arm(
        mode,
        manifest_temporary,
        manifest_path,
        coordination_directory,
        role,
    );
    let published = SnapshotRepository::publish(
        &mut store,
        build_id,
        &payload,
        SnapshotOptions::new(CHUNK_SIZE),
    )?;
    if !published.cleanup().is_complete() {
        return Err(io::Error::other(format!(
            "snapshot cleanup failed: {:?}",
            published.cleanup().failures()
        ))
        .into());
    }
    Ok(())
}

fn run_race(arguments: &[String]) -> HelperResult<()> {
    let root = PathBuf::from(required_argument(arguments, 0, "root")?);
    let build_id = required_argument(arguments, 1, "build id")?;
    let seed = required_argument(arguments, 2, "payload seed")?.parse::<u64>()?;
    let coordination_directory =
        PathBuf::from(required_argument(arguments, 3, "coordination directory")?);
    let role = required_argument(arguments, 4, "role")?;
    wait_for_marker(&coordination_directory.join("start"))?;

    let mut store = match DiskSnapshotStore::open(&root) {
        Ok(store) => store,
        Err(failure) if failure.kind() == SnapshotErrorKind::StoreBusy => {
            write_status(
                &coordination_directory,
                role,
                "busy",
                failure.diagnostic().as_bytes(),
            )?;
            return Ok(());
        }
        Err(failure) => {
            write_status(
                &coordination_directory,
                role,
                "error",
                failure.to_string().as_bytes(),
            )?;
            return Err(failure.into());
        }
    };
    write_status(
        &coordination_directory,
        role,
        "holding",
        build_id.as_bytes(),
    )?;
    wait_for_marker(&coordination_directory.join("release"))?;

    let payload = deterministic_state(seed);
    match SnapshotRepository::publish(
        &mut store,
        build_id,
        &payload,
        SnapshotOptions::new(CHUNK_SIZE),
    ) {
        Ok(published) => {
            write_status(
                &coordination_directory,
                role,
                "ok",
                format!("{} {}", build_id, published.manifest().chunk_count()).as_bytes(),
            )?;
            Ok(())
        }
        Err(failure) => {
            write_status(
                &coordination_directory,
                role,
                "error",
                failure.to_string().as_bytes(),
            )?;
            Err(failure.into())
        }
    }
}

fn required_argument<'a>(
    arguments: &'a [String],
    index: usize,
    label: &str,
) -> HelperResult<&'a str> {
    arguments
        .get(index)
        .map(String::as_str)
        .ok_or_else(|| usage_error(&format!("missing {label} argument")).into())
}

fn usage_error(message: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidInput, message)
}

fn deterministic_state(seed: u64) -> Vec<u8> {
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

fn truncate_half(path: &Path) -> io::Result<()> {
    let bytes = fs::read(path)?;
    let half = bytes.len().checked_div(2).ok_or_else(|| {
        io::Error::new(
            io::ErrorKind::InvalidData,
            "truncate length unexpectedly underflowed",
        )
    })?;
    let mut truncated = bytes;
    truncated.truncate(half);
    fs::write(path, truncated)
}

fn wait_for_marker(path: &Path) -> io::Result<()> {
    loop {
        if path.exists() {
            return Ok(());
        }
        thread::sleep(Duration::from_millis(5));
    }
}

fn wait_forever() -> ! {
    loop {
        thread::sleep(Duration::from_millis(25));
    }
}

fn write_status(
    coordination_directory: &Path,
    role: &str,
    suffix: &str,
    contents: &[u8],
) -> io::Result<()> {
    fs::write(
        coordination_directory.join(format!("{role}.{suffix}")),
        contents,
    )
}
