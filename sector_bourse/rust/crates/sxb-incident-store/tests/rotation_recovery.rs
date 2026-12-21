//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/tests/rotation_recovery.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   验证数量/字节轮转、重复轮转文件数不增长、临时/未引用包恢复，以及缺失/损坏索引或包
//!   被稳定 fail closed 拒绝，并复核完整回读包可通过 `sxb-incident` 离线校验。
//!
//! 边界与不变量：
//!   测试仅使用内存 fake；固定容量只作为存储配额，已保存包字节必须始终保持完整。
//!
//! 失败语义：
//!   文件数、记录集合、错误类别、摘要、索引或离线校验任一漂移都会使测试失败。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

mod support;

use support::{index_path, package_bytes, package_path, MemoryFileSystem, TestResult};
use sxb_incident::validate_offline;
use sxb_incident_store::{IncidentStore, IndexCorruption, StoreError, StorePolicy};

const ROOT: &str = "memory-rotation-store";

#[test]
fn thousand_incident_flood_rotation_keeps_file_count_bounded_and_records_valid() -> TestResult {
    let policy = StorePolicy::new(3, 1024 * 1024)?;
    let memory = MemoryFileSystem::new();
    let handle = memory.clone();
    let mut store = IncidentStore::open(memory, ROOT, policy)?;

    for tag in 1_u64..=1_000_u64 {
        let detail_len = usize::try_from(tag % 17)?;
        let bytes = package_bytes(tag, detail_len)?;
        let summary = store.publish(&bytes)?;
        assert_eq!(summary.stored().sequence(), tag);
        if tag > 3 {
            assert_eq!(summary.evicted().len(), 1);
            assert_eq!(summary.evicted()[0].sequence(), tag - 3);
        } else {
            assert!(summary.evicted().is_empty());
        }
        let names = handle.file_names()?;
        assert!(!names.iter().any(|name| name.ends_with(".tmp")));
        assert!(names.iter().filter(|name| name.ends_with(".sxbi")).count() <= 3);
    }

    let sequences: Vec<u64> = store.records().iter().map(|item| item.sequence()).collect();
    assert_eq!(sequences, vec![998, 999, 1_000]);
    let names = handle.file_names()?;
    assert_eq!(
        names.iter().filter(|name| name.ends_with(".sxbi")).count(),
        3
    );
    assert_eq!(names.len(), 4);
    assert!(names.contains(&"incidents.idx".to_owned()));
    for sequence in sequences {
        let bytes = store.read_package(sequence)?;
        validate_offline(&bytes)?;
    }
    drop(store);

    let reopened = IncidentStore::open(handle, ROOT, policy)?;
    assert_eq!(
        reopened
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>(),
        vec![998, 999, 1_000]
    );
    Ok(())
}

#[test]
fn byte_rotation_evicts_oldest_and_never_truncates_new_package() -> TestResult {
    let small = package_bytes(1, 0)?;
    let medium = package_bytes(2, 240)?;
    let large = package_bytes(3, 520)?;
    assert!(small.len() < medium.len());
    assert!(medium.len() < large.len());

    let quota_bytes = u64::try_from(medium.len() + large.len())?;
    let policy = StorePolicy::new(10, quota_bytes)?;
    let memory = MemoryFileSystem::new();
    let mut store = IncidentStore::open(memory, ROOT, policy)?;
    let first = store.publish(&small)?;
    assert!(first.evicted().is_empty());
    let second = store.publish(&medium)?;
    assert!(second.evicted().is_empty());
    let third = store.publish(&large)?;
    assert_eq!(third.evicted().len(), 1);
    assert_eq!(third.evicted()[0].sequence(), 1);

    let sequences: Vec<u64> = store.records().iter().map(|item| item.sequence()).collect();
    assert_eq!(sequences, vec![2, 3]);
    let total_bytes = store
        .records()
        .iter()
        .try_fold(0_u64, |total, item| total.checked_add(item.package_bytes()))
        .ok_or("stored byte total overflowed")?;
    assert_eq!(total_bytes, quota_bytes);
    assert_eq!(store.read_package(2)?, medium);
    assert_eq!(store.read_package(3)?, large);
    validate_offline(&store.read_package(3)?)?;
    Ok(())
}

#[test]
fn missing_corrupt_package_and_corrupt_index_fail_closed() -> TestResult {
    let policy = StorePolicy::new(2, 1024 * 1024)?;
    let memory = MemoryFileSystem::new();
    let mut store = IncidentStore::open(memory.clone(), ROOT, policy)?;
    store.publish(&package_bytes(1, 8)?)?;
    store.publish(&package_bytes(2, 16)?)?;
    drop(store);

    let missing = memory.fork()?;
    let missing_root = std::path::PathBuf::from(ROOT);
    missing.remove_raw(&package_path(&missing_root, 2))?;
    assert!(matches!(
        IncidentStore::open(missing, ROOT, policy),
        Err(StoreError::ReferencedPackageMissing { sequence: 2, .. })
    ));

    let corrupt_package = memory.fork()?;
    let corrupt_root = std::path::PathBuf::from(ROOT);
    corrupt_package.corrupt_raw_byte(&package_path(&corrupt_root, 2), 32)?;
    assert!(matches!(
        IncidentStore::open(corrupt_package, ROOT, policy),
        Err(StoreError::ReferencedPackageDigestMismatch { sequence: 2, .. })
    ));

    let corrupt_index_magic = memory.fork()?;
    corrupt_index_magic.corrupt_raw_byte(&index_path(&corrupt_root), 0)?;
    assert!(matches!(
        IncidentStore::open(corrupt_index_magic, ROOT, policy),
        Err(StoreError::IndexCorrupt(IndexCorruption::InvalidMagic))
    ));

    let corrupt_index_checksum = memory.fork()?;
    let index_bytes = corrupt_index_checksum
        .raw_file(&index_path(&corrupt_root))?
        .ok_or("index missing")?;
    let checksum_offset = index_bytes
        .len()
        .checked_sub(1)
        .ok_or("index unexpectedly empty")?;
    corrupt_index_checksum.corrupt_raw_byte(&index_path(&corrupt_root), checksum_offset)?;
    assert!(matches!(
        IncidentStore::open(corrupt_index_checksum, ROOT, policy),
        Err(StoreError::IndexCorrupt(IndexCorruption::ChecksumMismatch))
    ));
    Ok(())
}

#[test]
fn recovery_cleans_temporary_and_unreferenced_files_without_touching_committed() -> TestResult {
    let policy = StorePolicy::new(2, 1024 * 1024)?;
    let memory = MemoryFileSystem::new();
    let handle = memory.clone();
    let mut store = IncidentStore::open(memory, ROOT, policy)?;
    let committed = package_bytes(1, 24)?;
    store.publish(&committed)?;

    let root = std::path::PathBuf::from(ROOT);
    handle.put_raw(&root.join("incident.tmp"), b"partial package")?;
    handle.put_raw(&root.join("incidents.idx.tmp"), b"partial index")?;
    handle.put_raw(&package_path(&root, 9), &package_bytes(9, 16)?)?;
    let report = store.recover()?;
    assert_eq!(report.verified_records(), 1);
    assert_eq!(report.removed_temporary_files(), 2);
    assert_eq!(report.removed_orphaned_packages(), 1);
    assert_eq!(store.records().len(), 1);
    assert_eq!(store.read_package(1)?, committed);
    let names = handle.file_names()?;
    assert!(!names.iter().any(|name| name.ends_with(".tmp")));
    assert!(!names.contains(&"incident-0000000000000009.sxbi".to_owned()));
    Ok(())
}
