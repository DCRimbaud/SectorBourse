//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/tests/std_adapter.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   仅在系统临时目录验证标准库文件系统适配器的真实 write/sync/readback/rename/恢复路径。
//!
//! 边界与不变量：
//!   每个测试使用独立临时根目录并在析构时尽力清理，不接触生产存档、游戏目录或固定路径。
//!
//! 失败语义：
//!   任一路径创建、发布、轮转、恢复清理、离线校验或损坏拒绝失败都返回测试错误并立即失败。
//!
//! 最近修改：2026-12-19 22:06:27 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

mod support;

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};
use support::{package_bytes, package_path, TestResult};
use sxb_incident::validate_offline;
use sxb_incident_store::{IncidentStore, StdFileSystem, StoreError, StorePolicy};

static NEXT_TEMP_ID: AtomicU64 = AtomicU64::new(1);

struct TempDirectory {
    path: PathBuf,
}

impl TempDirectory {
    fn new() -> TestResult<Self> {
        let clock = SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos();
        let id = NEXT_TEMP_ID.fetch_add(1, Ordering::Relaxed);
        let name = format!("sxb-incident-store-{}-{clock}-{id}", std::process::id());
        let path = std::env::temp_dir().join(name);
        fs::create_dir_all(&path)?;
        Ok(Self { path })
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TempDirectory {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

#[test]
fn standard_library_adapter_roundtrips_rotates_recovers_and_rejects_corruption() -> TestResult {
    let temp = TempDirectory::new()?;
    let root = temp.path().join("incident-store");
    let policy = StorePolicy::new(2, 1024 * 1024)?;

    let mut store = IncidentStore::open(StdFileSystem, &root, policy)?;
    let packages = [
        package_bytes(1, 16)?,
        package_bytes(2, 120)?,
        package_bytes(3, 240)?,
        package_bytes(4, 48)?,
    ];
    for bytes in &packages {
        store.publish(bytes)?;
    }
    assert_eq!(
        store
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>(),
        vec![3, 4]
    );
    assert_eq!(store.read_package(4)?, packages[3]);
    validate_offline(&store.read_package(3)?)?;
    drop(store);

    fs::write(root.join("incident.tmp"), b"stale temporary package")?;
    fs::write(root.join("incidents.idx.tmp"), b"stale temporary index")?;
    fs::write(package_path(&root, 99), package_bytes(99, 8)?)?;

    let reopened = IncidentStore::open(StdFileSystem, &root, policy)?;
    assert_eq!(
        reopened
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>(),
        vec![3, 4]
    );
    assert!(!root.join("incident.tmp").exists());
    assert!(!root.join("incidents.idx.tmp").exists());
    assert!(!package_path(&root, 99).exists());

    let mut physical_entries = 0_usize;
    for entry in fs::read_dir(&root)? {
        let entry = entry?;
        let name = entry.file_name();
        assert!(
            !name.to_string_lossy().ends_with(".tmp"),
            "temporary file remained after recovery"
        );
        physical_entries = physical_entries.saturating_add(1);
    }
    assert_eq!(physical_entries, 3);
    drop(reopened);

    let latest_path = package_path(&root, 4);
    let mut corrupted = fs::read(&latest_path)?;
    let target = corrupted
        .get_mut(32)
        .ok_or("published package unexpectedly short")?;
    *target ^= 0x20;
    fs::write(&latest_path, corrupted)?;
    assert!(matches!(
        IncidentStore::open(StdFileSystem, &root, policy),
        Err(StoreError::ReferencedPackageDigestMismatch { sequence: 4, .. })
    ));
    Ok(())
}
