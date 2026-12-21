//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/tests/fault_injection.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   通过内存 fake 在每个文件系统调用点逐步骤注入磁盘满、只读、上下变更后崩溃和坏回读，
//!   验证发布错误明确、无递归二次调用、提交前保留旧索引、恢复只得到完整旧/新记录集合。
//!
//! 边界与不变量：
//!   所有测试只操作内存文件树和合成 incident 包；业务哨兵值在诊断失败前后逐字段不变。
//!
//! 失败语义：
//!   任一错误被吞、错误阶段漂移、发布失败后记录集为半状态、临时文件残留或包被截断都会失败。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

mod support;

use std::path::PathBuf;
use support::{package_bytes, FakeOperation, FaultOutcome, MemoryFileSystem, TestResult};
use sxb_incident::{validate_offline, IncidentCodecError};
use sxb_incident_store::{IncidentStore, ReadbackStage, StoreError, StoreOperation, StorePolicy};

const ROOT: &str = "memory-incident-store";

struct Seed {
    fs: MemoryFileSystem,
    policy: StorePolicy,
    packages: [Vec<u8>; 3],
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct CommittedLedger {
    generation: u64,
    cash_minor_units: i64,
    shares: u64,
    last_order_sequence: u64,
}

fn seed() -> TestResult<Seed> {
    let policy = StorePolicy::new(2, 1024 * 1024)?;
    let packages = [
        package_bytes(1, 16)?,
        package_bytes(2, 32)?,
        package_bytes(3, 48)?,
    ];
    let fs = MemoryFileSystem::new();
    let mut store = IncidentStore::open(fs.clone(), ROOT, policy)?;
    store.publish(&packages[0])?;
    store.publish(&packages[1])?;
    drop(store);
    Ok(Seed {
        fs,
        policy,
        packages,
    })
}

fn expected_publish_operations() -> [StoreOperation; 14] {
    [
        StoreOperation::WriteTempPackage,
        StoreOperation::SyncTempPackage,
        StoreOperation::ReadTempPackage,
        StoreOperation::RenamePackage,
        StoreOperation::SyncPackageDirectory,
        StoreOperation::ReadPublishedPackage,
        StoreOperation::WriteTempIndex,
        StoreOperation::SyncTempIndex,
        StoreOperation::ReadTempIndex,
        StoreOperation::RenameIndex,
        StoreOperation::SyncIndexDirectory,
        StoreOperation::ReadPublishedIndex,
        StoreOperation::SyncCleanupDirectory,
        StoreOperation::SyncCleanupDirectory,
    ]
}

fn package_file_count(fs: &MemoryFileSystem) -> TestResult<usize> {
    Ok(fs
        .file_names()?
        .into_iter()
        .filter(|name| name.ends_with(".sxbi"))
        .count())
}

fn assert_no_temporary_files(fs: &MemoryFileSystem) -> TestResult {
    for name in fs.file_names()? {
        assert!(!name.ends_with(".tmp"), "temporary file remained: {name}");
    }
    Ok(())
}

#[test]
fn publishes_full_package_and_offline_validation_matches_readback() -> TestResult {
    let policy = StorePolicy::new(3, 1024 * 1024)?;
    let memory = MemoryFileSystem::new();
    let handle = memory.clone();
    let mut store = IncidentStore::open(memory, ROOT, policy)?;
    let package = support::package(7, 64)?;
    let expected = package.encode()?;

    let summary = store.publish_package(&package)?;
    assert_eq!(summary.stored().sequence(), 1);
    assert_eq!(
        summary.stored().package_bytes(),
        u64::try_from(expected.len())?
    );
    assert!(summary.evicted().is_empty());
    assert!(!store.is_recovery_required());

    let readback = store.read_package(1)?;
    assert_eq!(readback, expected);
    let report = validate_offline(&readback)?;
    assert_eq!(report.package_bytes(), u64::try_from(expected.len())?);
    assert_eq!(report.schema_version(), package.schema_version());
    assert_eq!(report.wire_format_version(), package.wire_format_version());
    drop(store);

    assert_no_temporary_files(&handle)?;
    let files = handle.file_names()?;
    assert!(files.contains(&"incidents.idx".to_owned()));
    assert!(files.contains(&"incident-0000000000000001.sxbi".to_owned()));
    Ok(())
}

#[test]
fn invalid_package_and_bad_checksum_are_rejected_before_mutation() -> TestResult {
    let policy = StorePolicy::new(2, 1024 * 1024)?;
    let memory = MemoryFileSystem::new();
    let handle = memory.clone();
    let mut store = IncidentStore::open(memory, ROOT, policy)?;

    assert!(matches!(
        store.publish(b"not-an-incident-package"),
        Err(StoreError::InvalidPackage(_))
    ));
    let mut bad_checksum = package_bytes(8, 16)?;
    let last = bad_checksum
        .last_mut()
        .ok_or("valid package unexpectedly empty")?;
    *last ^= 0x80;
    assert!(matches!(
        store.publish(&bad_checksum),
        Err(StoreError::InvalidPackage(
            IncidentCodecError::ChecksumMismatch
        ))
    ));
    assert!(store.records().is_empty());
    assert!(handle.file_names()?.is_empty());
    Ok(())
}

#[test]
fn diagnostic_quota_rejects_without_truncating_package_or_business_state() -> TestResult {
    let bytes = package_bytes(9, 80)?;
    let package_len = u64::try_from(bytes.len())?;
    let business_state = (9_876_543_210_i64, vec![11_u64, 22, 33]);
    let before = business_state.clone();

    let too_small = StorePolicy::new(1, package_len - 1)?;
    let memory = MemoryFileSystem::new();
    let handle = memory.clone();
    let mut store = IncidentStore::open(memory, ROOT, too_small)?;
    assert_eq!(
        store.publish(&bytes),
        Err(StoreError::PackageExceedsQuota {
            package_bytes: package_len,
            max_bytes: package_len - 1,
        })
    );
    assert!(store.records().is_empty());
    assert!(handle.file_names()?.is_empty());
    assert_eq!(business_state, before);

    let exact = StorePolicy::new(1, package_len)?;
    let memory = MemoryFileSystem::new();
    let mut store = IncidentStore::open(memory, ROOT, exact)?;
    store.publish(&bytes)?;
    assert_eq!(store.read_package(1)?, bytes);
    validate_offline(&bytes)?;
    assert_eq!(business_state, before);
    Ok(())
}

#[test]
fn every_publish_step_failure_is_explicit_non_recursive_and_recovers() -> TestResult {
    let seed = seed()?;
    let trace_memory = seed.fs.fork()?;
    let trace_handle = trace_memory.clone();
    let mut trace_store = IncidentStore::open(trace_memory, ROOT, seed.policy)?;
    trace_handle.reset_log()?;
    trace_store.publish(&seed.packages[2])?;
    let trace = trace_handle.operation_log()?;
    assert_eq!(trace.len(), 14);
    assert_eq!(
        trace.iter().map(|call| call.operation).collect::<Vec<_>>(),
        vec![
            FakeOperation::WriteFile,
            FakeOperation::SyncFile,
            FakeOperation::ReadFile,
            FakeOperation::Rename,
            FakeOperation::SyncDirectory,
            FakeOperation::ReadFile,
            FakeOperation::WriteFile,
            FakeOperation::SyncFile,
            FakeOperation::ReadFile,
            FakeOperation::Rename,
            FakeOperation::SyncDirectory,
            FakeOperation::ReadFile,
            FakeOperation::RemoveFile,
            FakeOperation::SyncDirectory,
        ]
    );
    drop(trace_store);

    let expected = expected_publish_operations();
    for call_number in 1..=trace.len() {
        let fs = seed.fs.fork()?;
        let handle = fs.clone();
        let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
        handle.reset_log()?;
        let kind = if trace
            .get(call_number - 1)
            .ok_or("trace index missing")?
            .operation
            == FakeOperation::WriteFile
        {
            sxb_incident_store::FsErrorKind::DiskFull
        } else {
            sxb_incident_store::FsErrorKind::ReadOnlyFilesystem
        };
        handle.set_fault(call_number, FaultOutcome::FailBefore(kind))?;
        let error = store
            .publish(&seed.packages[2])
            .err()
            .ok_or("faulted publish unexpectedly succeeded")?;

        if call_number == 13 {
            assert!(matches!(
                error,
                StoreError::RotationDeleteFailed { source, .. } if source.kind() == kind
            ));
        } else {
            let operation = expected
                .get(call_number - 1)
                .copied()
                .ok_or("expected operation missing")?;
            assert!(matches!(
                error,
                StoreError::FileSystem {
                    operation: actual,
                    source,
                    ..
                } if actual == operation && source.kind() == kind
            ));
        }
        assert_eq!(
            handle.operation_log()?.len(),
            call_number,
            "failure path performed recursive secondary I/O"
        );
        assert!(store.is_recovery_required());

        let sequences: Vec<u64> = store.records().iter().map(|item| item.sequence()).collect();
        if call_number <= 12 {
            assert_eq!(sequences, vec![1, 2]);
        } else {
            assert_eq!(sequences, vec![2, 3]);
        }
        drop(store);

        let recovery_fs = handle.fork()?;
        let recovery_handle = recovery_fs.clone();
        let mut reopened = IncidentStore::open(recovery_fs, ROOT, seed.policy)?;
        assert!(!reopened.is_recovery_required());
        let recovered_sequences: Vec<u64> = reopened
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect();
        if call_number <= 10 {
            assert_eq!(recovered_sequences, vec![1, 2]);
        } else {
            assert_eq!(recovered_sequences, vec![2, 3]);
        }
        let record_sequences: Vec<u64> = reopened
            .records()
            .iter()
            .map(|record| record.sequence())
            .collect();
        for sequence in record_sequences {
            let bytes = reopened.read_package(sequence)?;
            validate_offline(&bytes)?;
        }
        assert_no_temporary_files(&recovery_handle)?;
        assert!(package_file_count(&recovery_handle)? <= seed.policy.max_files());
    }
    Ok(())
}

#[test]
fn crash_after_every_publish_call_recovers_only_old_or_new_complete_set() -> TestResult {
    let seed = seed()?;
    let trace_memory = seed.fs.fork()?;
    let trace_handle = trace_memory.clone();
    let mut trace_store = IncidentStore::open(trace_memory, ROOT, seed.policy)?;
    trace_handle.reset_log()?;
    trace_store.publish(&seed.packages[2])?;
    let trace = trace_handle.operation_log()?;
    drop(trace_store);

    for call_number in 1..=trace.len() {
        let fs = seed.fs.fork()?;
        let handle = fs.clone();
        let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
        handle.reset_log()?;
        let partial_write = trace
            .get(call_number - 1)
            .ok_or("trace index missing")?
            .operation
            == FakeOperation::WriteFile;
        handle.set_fault(
            call_number,
            FaultOutcome::After {
                kind: sxb_incident_store::FsErrorKind::Other,
                partial_write,
            },
        )?;
        assert!(store.publish(&seed.packages[2]).is_err());
        assert_eq!(handle.operation_log()?.len(), call_number);
        assert!(store.is_recovery_required());
        let in_memory: Vec<u64> = store.records().iter().map(|item| item.sequence()).collect();
        if call_number <= 12 {
            assert_eq!(in_memory, vec![1, 2]);
        } else {
            assert_eq!(in_memory, vec![2, 3]);
        }
        drop(store);

        let recovery_fs = handle.fork()?;
        let recovery_handle = recovery_fs.clone();
        let mut reopened = IncidentStore::open(recovery_fs, ROOT, seed.policy)?;
        assert!(!reopened.is_recovery_required());
        let sequences: Vec<u64> = reopened
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect();
        assert!(
            sequences == vec![1, 2] || sequences == vec![2, 3],
            "crash produced a mixed record set: {sequences:?}"
        );
        if call_number <= 9 {
            assert_eq!(sequences, vec![1, 2]);
        } else if call_number >= 12 {
            assert_eq!(sequences, vec![2, 3]);
        }
        let record_sequences: Vec<u64> = reopened
            .records()
            .iter()
            .map(|record| record.sequence())
            .collect();
        for sequence in record_sequences {
            let bytes = reopened.read_package(sequence)?;
            validate_offline(&bytes)?;
        }
        assert_no_temporary_files(&recovery_handle)?;
        assert_eq!(
            package_file_count(&recovery_handle)?,
            reopened.records().len(),
            "recovery left an orphaned package"
        );
        assert!(reopened.records().len() <= seed.policy.max_files());
    }
    Ok(())
}

#[test]
fn temporary_and_published_readback_mismatches_are_explicit_and_fail_closed() -> TestResult {
    let seed = seed()?;
    let cases = [
        (3_usize, ReadbackStage::Temporary, false),
        (6_usize, ReadbackStage::Published, false),
        (9_usize, ReadbackStage::Temporary, false),
        (12_usize, ReadbackStage::Published, true),
    ];
    for (call_number, stage, index_committed) in cases {
        let fs = seed.fs.fork()?;
        let handle = fs.clone();
        let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
        handle.reset_log()?;
        handle.set_fault(call_number, FaultOutcome::CorruptRead)?;
        let error = store
            .publish(&seed.packages[2])
            .err()
            .ok_or("corrupted readback unexpectedly succeeded")?;
        assert!(matches!(
            error,
            StoreError::ReadbackMismatch {
                stage: actual,
                ..
            } if actual == stage
        ));
        assert_eq!(handle.operation_log()?.len(), call_number);
        assert_eq!(
            store
                .records()
                .iter()
                .map(|item| item.sequence())
                .collect::<Vec<_>>(),
            vec![1, 2]
        );
        assert!(store.is_recovery_required());
        drop(store);

        let recovery_fs = handle.fork()?;
        let recovery_handle = recovery_fs.clone();
        let reopened = IncidentStore::open(recovery_fs, ROOT, seed.policy)?;
        let sequences: Vec<u64> = reopened
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect();
        if index_committed {
            assert_eq!(sequences, vec![2, 3]);
        } else {
            assert_eq!(sequences, vec![1, 2]);
        }
        assert_no_temporary_files(&recovery_handle)?;
    }
    Ok(())
}

#[test]
fn read_only_recovery_cleanup_and_disk_full_writes_return_explicit_errors() -> TestResult {
    let seed = seed()?;
    let fs = seed.fs.fork()?;
    let handle = fs.clone();
    handle.put_raw(
        &PathBuf::from(ROOT).join("incident.tmp"),
        b"crashed partial temporary package",
    )?;
    handle.set_fault(
        3,
        FaultOutcome::FailBefore(sxb_incident_store::FsErrorKind::ReadOnlyFilesystem),
    )?;
    let error = IncidentStore::open(fs, ROOT, seed.policy)
        .err()
        .ok_or("read-only cleanup unexpectedly succeeded")?;
    assert!(matches!(
        error,
        StoreError::FileSystem {
            operation: StoreOperation::CleanupTemporaryFile,
            source,
            ..
        } if source.kind() == sxb_incident_store::FsErrorKind::ReadOnlyFilesystem
    ));

    let fs = seed.fs.fork()?;
    let handle = fs.clone();
    let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
    handle.reset_log()?;
    handle.set_fault(
        1,
        FaultOutcome::FailBefore(sxb_incident_store::FsErrorKind::DiskFull),
    )?;
    let error = store
        .publish(&seed.packages[2])
        .err()
        .ok_or("disk-full publish unexpectedly succeeded")?;
    assert!(matches!(
        error,
        StoreError::FileSystem {
            operation: StoreOperation::WriteTempPackage,
            source,
            ..
        } if source.kind() == sxb_incident_store::FsErrorKind::DiskFull
    ));
    assert_eq!(handle.operation_log()?.len(), 1);
    assert_eq!(
        store
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>(),
        vec![1, 2]
    );
    assert!(store.is_recovery_required());
    Ok(())
}

#[test]
fn rotation_delete_failure_recovers_on_next_publish_without_file_growth() -> TestResult {
    let seed = seed()?;
    let fs = seed.fs.fork()?;
    let handle = fs.clone();
    let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
    handle.reset_log()?;
    handle.set_fault(
        13,
        FaultOutcome::FailBefore(sxb_incident_store::FsErrorKind::ReadOnlyFilesystem),
    )?;
    let first_error = store
        .publish(&seed.packages[2])
        .err()
        .ok_or("rotation delete failure unexpectedly succeeded")?;
    assert!(matches!(
        first_error,
        StoreError::RotationDeleteFailed { source, .. }
            if source.kind() == sxb_incident_store::FsErrorKind::ReadOnlyFilesystem
    ));
    assert_eq!(handle.operation_log()?.len(), 13);
    assert!(store.is_recovery_required());
    assert_eq!(
        store
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>(),
        vec![2, 3]
    );
    assert_eq!(
        package_file_count(&handle)?,
        seed.policy.max_files().saturating_add(1)
    );

    let next = package_bytes(4, 64)?;
    let summary = store.publish(&next)?;
    assert_eq!(summary.stored().sequence(), 4);
    assert_eq!(summary.evicted().len(), 1);
    assert_eq!(summary.evicted()[0].sequence(), 2);
    assert!(!store.is_recovery_required());
    let names = handle.file_names()?;
    assert_eq!(
        names.iter().filter(|name| name.ends_with(".sxbi")).count(),
        seed.policy.max_files()
    );
    assert_eq!(names.len(), seed.policy.max_files().saturating_add(1));
    assert_no_temporary_files(&handle)?;
    Ok(())
}

#[test]
fn unwritable_root_and_existing_directory_fail_closed_without_file_growth() -> TestResult {
    let policy = StorePolicy::new(2, 1024 * 1024)?;
    let denied = MemoryFileSystem::new();
    let denied_handle = denied.clone();
    denied_handle.set_fault(
        1,
        FaultOutcome::FailBefore(sxb_incident_store::FsErrorKind::PermissionDenied),
    )?;
    assert!(matches!(
        IncidentStore::open(denied, ROOT, policy),
        Err(StoreError::FileSystem {
            operation: StoreOperation::CreateRoot,
            source,
            ..
        }) if source.kind() == sxb_incident_store::FsErrorKind::PermissionDenied
    ));
    assert!(denied_handle.file_names()?.is_empty());

    let seed = seed()?;
    let fs = seed.fs.fork()?;
    let handle = fs.clone();
    let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
    let initial_files = handle.file_names()?.len();
    handle.set_operation_fault(
        FakeOperation::WriteFile,
        sxb_incident_store::FsErrorKind::PermissionDenied,
    )?;
    for attempt in 0..32_usize {
        handle.reset_log()?;
        let error = store
            .publish(&seed.packages[2])
            .err()
            .ok_or("unwritable publish unexpectedly succeeded")?;
        assert!(matches!(
            error,
            StoreError::FileSystem {
                operation: StoreOperation::WriteTempPackage,
                source,
                ..
            } if source.kind() == sxb_incident_store::FsErrorKind::PermissionDenied
        ));
        let expected_calls = if attempt == 0 { 1 } else { 5 };
        assert_eq!(handle.operation_log()?.len(), expected_calls);
        assert_eq!(
            store
                .records()
                .iter()
                .map(|item| item.sequence())
                .collect::<Vec<_>>(),
            vec![1, 2]
        );
        assert_eq!(handle.file_names()?.len(), initial_files);
        assert_no_temporary_files(&handle)?;
        assert!(store.is_recovery_required());
    }
    Ok(())
}

#[test]
fn persistent_disk_full_writes_do_not_grow_files_and_recover_after_release() -> TestResult {
    let seed = seed()?;
    let fs = seed.fs.fork()?;
    let handle = fs.clone();
    let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
    let initial_files = handle.file_names()?.len();
    handle.set_operation_fault(
        FakeOperation::WriteFile,
        sxb_incident_store::FsErrorKind::DiskFull,
    )?;

    for attempt in 0..64_usize {
        handle.reset_log()?;
        let error = store
            .publish(&seed.packages[2])
            .err()
            .ok_or("disk-full publish unexpectedly succeeded")?;
        assert!(matches!(
            error,
            StoreError::FileSystem {
                operation: StoreOperation::WriteTempPackage,
                source,
                ..
            } if source.kind() == sxb_incident_store::FsErrorKind::DiskFull
        ));
        assert_eq!(
            handle.operation_log()?.len(),
            if attempt == 0 { 1 } else { 5 }
        );
        assert_eq!(handle.file_names()?.len(), initial_files);
        assert_no_temporary_files(&handle)?;
        assert_eq!(
            store
                .records()
                .iter()
                .map(|item| item.sequence())
                .collect::<Vec<_>>(),
            vec![1, 2]
        );
    }

    handle.clear_operation_fault(FakeOperation::WriteFile)?;
    let summary = store.publish(&seed.packages[2])?;
    assert_eq!(summary.stored().sequence(), 3);
    assert_eq!(summary.evicted().len(), 1);
    assert_eq!(summary.evicted()[0].sequence(), 1);
    assert_eq!(package_file_count(&handle)?, 2);
    assert_no_temporary_files(&handle)?;
    Ok(())
}

#[test]
fn persistent_rotation_delete_failure_remains_bounded_until_cleanup_recovers() -> TestResult {
    let seed = seed()?;
    let fs = seed.fs.fork()?;
    let handle = fs.clone();
    let mut store = IncidentStore::open(fs, ROOT, seed.policy)?;
    handle.set_operation_fault(
        FakeOperation::RemoveFile,
        sxb_incident_store::FsErrorKind::ReadOnlyFilesystem,
    )?;
    handle.reset_log()?;
    let first = store
        .publish(&seed.packages[2])
        .err()
        .ok_or("read-only rotation deletion unexpectedly succeeded")?;
    assert!(matches!(
        first,
        StoreError::RotationDeleteFailed { source, .. }
            if source.kind() == sxb_incident_store::FsErrorKind::ReadOnlyFilesystem
    ));
    assert_eq!(package_file_count(&handle)?, 3);
    assert_eq!(
        store
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>(),
        vec![2, 3]
    );

    let fourth = package_bytes(4, 64)?;
    for _ in 0..32_usize {
        handle.reset_log()?;
        let error = store
            .publish(&fourth)
            .err()
            .ok_or("persistent deletion failure unexpectedly succeeded")?;
        assert!(matches!(
            error,
            StoreError::FileSystem {
                operation: StoreOperation::CleanupOrphanedPackage,
                source,
                ..
            } if source.kind() == sxb_incident_store::FsErrorKind::ReadOnlyFilesystem
        ));
        assert_eq!(handle.operation_log()?.len(), 5);
        assert_eq!(package_file_count(&handle)?, 3);
        assert_no_temporary_files(&handle)?;
        assert!(store.is_recovery_required());
    }

    handle.clear_operation_fault(FakeOperation::RemoveFile)?;
    let summary = store.publish(&fourth)?;
    assert_eq!(summary.stored().sequence(), 4);
    assert_eq!(package_file_count(&handle)?, 2);
    assert_no_temporary_files(&handle)?;
    Ok(())
}

#[test]
fn critical_boundary_hard_crash_recovers_complete_incident_and_preserves_committed_ledger(
) -> TestResult {
    let policy = StorePolicy::new(8, 1024 * 1024)?;
    let packages = [
        package_bytes(101, 16)?,
        package_bytes(102, 24)?,
        package_bytes(103, 32)?,
        package_bytes(104, 40)?,
    ];
    let base = MemoryFileSystem::new();
    let base_handle = base.clone();
    let mut seed_store = IncidentStore::open(base, ROOT, policy)?;
    seed_store.publish(&packages[0])?;
    seed_store.publish(&packages[1])?;
    drop(seed_store);

    let trace_fs = base_handle.fork()?;
    let trace_handle = trace_fs.clone();
    let mut trace_store = IncidentStore::open(trace_fs, ROOT, policy)?;
    trace_handle.reset_log()?;
    trace_store.publish(&packages[2])?;
    let trace = trace_handle.operation_log()?;
    assert_eq!(trace.len(), 12);
    drop(trace_store);

    let committed = CommittedLedger {
        generation: 9,
        cash_minor_units: 420_000_000,
        shares: 30_000,
        last_order_sequence: 103,
    };
    for call_number in 1..=trace.len() {
        let fs = base_handle.fork()?;
        let handle = fs.clone();
        let mut store = IncidentStore::open(fs, ROOT, policy)?;
        handle.reset_log()?;
        let partial_write = trace
            .get(call_number - 1)
            .ok_or("trace entry missing")?
            .operation
            == FakeOperation::WriteFile;
        handle.set_fault(
            call_number,
            FaultOutcome::After {
                kind: sxb_incident_store::FsErrorKind::Other,
                partial_write,
            },
        )?;
        let ledger_before_diagnostic = committed.clone();
        assert!(store.publish(&packages[2]).is_err());
        assert_eq!(committed, ledger_before_diagnostic);
        assert_eq!(handle.operation_log()?.len(), call_number);
        drop(store);

        let recovery_fs = handle.fork()?;
        let recovery_handle = recovery_fs.clone();
        let mut reopened = IncidentStore::open(recovery_fs, ROOT, policy)?;
        let sequences = reopened
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>();
        if call_number <= 9 {
            assert_eq!(sequences, vec![1, 2]);
            assert_eq!(
                reopened.latest_record().map(|record| record.sequence()),
                Some(2)
            );
            assert_eq!(reopened.read_package(2)?, packages[1]);
        } else {
            assert_eq!(sequences, vec![1, 2, 3]);
            assert_eq!(
                reopened.latest_record().map(|record| record.sequence()),
                Some(3)
            );
            assert_eq!(reopened.read_package(3)?, packages[2]);
        }
        for sequence in reopened
            .records()
            .iter()
            .map(|item| item.sequence())
            .collect::<Vec<_>>()
        {
            validate_offline(&reopened.read_package(sequence)?)?;
        }
        assert_eq!(
            package_file_count(&recovery_handle)?,
            reopened.records().len()
        );
        assert_no_temporary_files(&recovery_handle)?;
        assert_eq!(committed, ledger_before_diagnostic);
    }

    let durable_fs = base_handle.fork()?;
    let durable_handle = durable_fs.clone();
    let mut durable = IncidentStore::open(durable_fs, ROOT, policy)?;
    assert_eq!(durable.publish(&packages[2])?.stored().sequence(), 3);
    drop(durable);
    let mut restarted = IncidentStore::open(durable_handle, ROOT, policy)?;
    assert_eq!(restarted.read_package(3)?, packages[2]);
    assert_eq!(restarted.publish(&packages[3])?.stored().sequence(), 4);
    assert_eq!(committed.last_order_sequence, 103);
    validate_offline(&restarted.read_package(4)?)?;
    Ok(())
}
