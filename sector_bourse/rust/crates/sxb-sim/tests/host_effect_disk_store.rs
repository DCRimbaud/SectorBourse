//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/tests/host_effect_disk_store.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   用真实系统临时目录验证宿主效果检查点存储的文件写入、同步、稳定回读、原子替换、单写者锁、
//!   打开验证、重开恢复和固定物理文件数增长边界。
//!
//! 边界与不变量：
//!   每个用例独占独立临时目录并在结束时递归清理；故障只围绕真实临时文件操作注入，不接触游戏
//!   存档、安装目录、JNI、Campaign 或游戏进程。manifest 替换前失败恢复旧检查点，替换后不确定
//!   结果必须重开读回确定新状态，损坏或尾部字节必须 fail closed。
//!
//! 已知风险：
//!   这是离线真实临时磁盘证据，不代表 Windows 目录项刷盘或真实 Campaign 掉电已通过；目录同步
//!   在 Windows 上按平台能力退化，真实宿主证据仍归 B12。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use sxb_sim::{HostEffectDiskFaultV1, HostEffectDiskStoreErrorCodeV1, HostEffectDiskStoreV1};

static NEXT_DIRECTORY: AtomicU64 = AtomicU64::new(1);

struct TemporaryDirectory {
    path: PathBuf,
}

impl TemporaryDirectory {
    fn new() -> Result<Self, Box<dyn std::error::Error>> {
        let base = std::env::temp_dir();
        loop {
            let sequence = NEXT_DIRECTORY.fetch_add(1, Ordering::Relaxed);
            let path = base.join(format!(
                "sxb-host-effect-disk-{}-{sequence}",
                std::process::id()
            ));
            match fs::create_dir(&path) {
                Ok(()) => return Ok(Self { path }),
                Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(error) => return Err(error.into()),
            }
        }
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TemporaryDirectory {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

#[test]
fn roundtrip_reopen_lock_and_constant_physical_growth() -> Result<(), Box<dyn std::error::Error>> {
    let directory = TemporaryDirectory::new()?;
    let store_root = directory.path().join("store");
    let payload = vec![0x5a_u8; 4_096];
    {
        let mut store = HostEffectDiskStoreV1::open(&store_root)?;
        assert_eq!(store.generation(), 0);
        assert_eq!(store.load()?, None);
        let busy = match HostEffectDiskStoreV1::open(&store_root) {
            Ok(_) => return Err("second writer unexpectedly opened the locked store".into()),
            Err(failure) => failure,
        };
        assert_eq!(busy.code(), HostEffectDiskStoreErrorCodeV1::StoreBusy);
        let mut bytes_at_two = None;
        let mut files_at_two = None;
        for expected_generation in 1_u64..=64 {
            assert_eq!(store.commit(&payload)?, expected_generation);
            assert_eq!(store.load()?, Some(payload.clone()));
            let (files, bytes) = store.physical_stats()?;
            let expected_files = if expected_generation == 1 { 3 } else { 4 };
            assert_eq!(files, expected_files);
            if expected_generation == 2 {
                files_at_two = Some(files);
                bytes_at_two = Some(bytes);
            }
        }
        let (files_at_tail, bytes_at_tail) = store.physical_stats()?;
        assert_eq!(files_at_two, Some(files_at_tail));
        assert_eq!(bytes_at_two, Some(bytes_at_tail));
        assert_eq!(files_at_tail, 4);
    }
    {
        let store = HostEffectDiskStoreV1::open(&store_root)?;
        assert_eq!(store.generation(), 64);
        assert_eq!(store.load()?, Some(payload));
    }
    Ok(())
}

#[test]
fn temporary_disk_faults_leave_old_or_new_complete_checkpoint(
) -> Result<(), Box<dyn std::error::Error>> {
    let old_payload = b"old-complete-checkpoint".to_vec();
    let new_payload = b"new-complete-checkpoint-after-fault".to_vec();
    let faults = [
        (HostEffectDiskFaultV1::PartialTemporaryWrite, false),
        (HostEffectDiskFaultV1::TemporarySync, false),
        (HostEffectDiskFaultV1::BeforeSlotRename, false),
        (HostEffectDiskFaultV1::AfterSlotRename, false),
        (HostEffectDiskFaultV1::ManifestReadbackMismatch, false),
        (HostEffectDiskFaultV1::ManifestBeforeRename, false),
        (HostEffectDiskFaultV1::ManifestAfterRename, true),
    ];
    for (fault, new_is_visible) in faults {
        let directory = TemporaryDirectory::new()?;
        let store_root = directory.path().join("store");
        {
            let mut store = HostEffectDiskStoreV1::open(&store_root)?;
            assert_eq!(store.commit(&old_payload)?, 1);
            let failure = match store.commit_with_fault(&new_payload, Some(fault)) {
                Ok(_) => return Err(format!("{fault:?} unexpectedly succeeded").into()),
                Err(failure) => failure,
            };
            let expected_code = match fault {
                HostEffectDiskFaultV1::ManifestReadbackMismatch => {
                    HostEffectDiskStoreErrorCodeV1::Corrupt
                }
                _ => HostEffectDiskStoreErrorCodeV1::InjectedFault,
            };
            assert_eq!(failure.code(), expected_code);
            let expected = if new_is_visible {
                new_payload.as_slice()
            } else {
                old_payload.as_slice()
            };
            assert_eq!(store.load()?.as_deref(), Some(expected));
            assert_eq!(store.generation(), if new_is_visible { 2 } else { 1 });
        }
        {
            let reopened = HostEffectDiskStoreV1::open(&store_root)?;
            let expected = if new_is_visible {
                new_payload.as_slice()
            } else {
                old_payload.as_slice()
            };
            assert_eq!(reopened.load()?.as_deref(), Some(expected));
            let (files, _) = reopened.physical_stats()?;
            assert!(files <= 4, "fault {fault:?} left {files} physical files");
        }
    }
    Ok(())
}

#[test]
fn corrupt_or_trailing_disk_bytes_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
    for corrupt_manifest in [false, true] {
        let directory = TemporaryDirectory::new()?;
        let store_root = directory.path().join("store");
        let active_slot = {
            let mut store = HostEffectDiskStoreV1::open(&store_root)?;
            let _ = store.commit(b"durable-host-effect-state")?;
            store
                .active_slot()
                .ok_or("committed store has no active slot")?
        };
        let target = if corrupt_manifest {
            store_root.join("manifest.bin")
        } else {
            store_root.join(format!(
                "slot-{}.bin",
                if active_slot == 0 { "a" } else { "b" }
            ))
        };
        let mut bytes = fs::read(&target)?;
        if let Some(first) = bytes.first_mut() {
            *first ^= 0x01;
        }
        fs::write(&target, bytes)?;
        let failure = match HostEffectDiskStoreV1::open(&store_root) {
            Ok(_) => return Err("corrupt checkpoint unexpectedly opened".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), HostEffectDiskStoreErrorCodeV1::Corrupt);
    }
    for tail_case in ["slot", "manifest"] {
        let directory = TemporaryDirectory::new()?;
        let store_root = directory.path().join("store");
        let active_slot = {
            let mut store = HostEffectDiskStoreV1::open(&store_root)?;
            let _ = store.commit(b"tail-sensitive-state")?;
            store
                .active_slot()
                .ok_or("committed store has no tail-sensitive slot")?
        };
        let path = if tail_case == "manifest" {
            store_root.join("manifest.bin")
        } else {
            store_root.join(format!(
                "slot-{}.bin",
                if active_slot == 0 { "a" } else { "b" }
            ))
        };
        let mut bytes = fs::read(&path)?;
        bytes.push(0);
        fs::write(&path, bytes)?;
        assert!(HostEffectDiskStoreV1::open(&store_root).is_err());
    }
    Ok(())
}

#[test]
fn temporary_directories_clean_after_store_drop() -> Result<(), Box<dyn std::error::Error>> {
    let path = {
        let directory = TemporaryDirectory::new()?;
        let path = directory.path().to_path_buf();
        {
            let mut store = HostEffectDiskStoreV1::open(path.join("store"))?;
            let _ = store.commit(b"cleanup")?;
        }
        assert!(path.join("store").exists());
        path
    };
    assert!(!path.exists());
    Ok(())
}
