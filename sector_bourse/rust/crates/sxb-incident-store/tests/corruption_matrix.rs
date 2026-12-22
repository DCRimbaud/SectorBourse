//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident-store/tests/corruption_matrix.rs
//! Crate：sxb-incident-store
//!
//! 职责：
//!   对已提交索引和引用包执行全位置截断、插入、删除、位翻转，并验证缺失索引时
//!   不会把仍存在的派生包静默当作孤儿删除。
//!
//! 边界与不变量：
//!   测试只操作内存文件系统与合成 incident 包，不访问正式存档、游戏目录或外部服务。
//!
//! 失败语义：
//!   任一回读损坏被接受、打开失败却改写既有文件、重复失败打开产生新文件或增长，
//!   以及索引缺失时静默删除包文件都会使测试失败。
//!
//! 最近修改：2026-12-22 18:43:19 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

mod support;

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use support::{index_path, package_bytes, package_path, MemoryFileSystem, TestResult};
use sxb_incident_store::{IncidentStore, StoreError, StorePolicy};

const ROOT: &str = "memory-corruption-store";

fn root_path() -> PathBuf {
    PathBuf::from(ROOT)
}

fn snapshot_files(fs: &MemoryFileSystem, root: &Path) -> TestResult<BTreeMap<String, Vec<u8>>> {
    let mut snapshot = BTreeMap::new();
    for name in fs.file_names()? {
        let path = root.join(&name);
        let bytes = fs
            .raw_file(&path)?
            .ok_or_else(|| format!("listed file disappeared: {}", path.display()))?;
        snapshot.insert(name, bytes);
    }
    Ok(snapshot)
}

fn seed_store() -> TestResult<(MemoryFileSystem, StorePolicy, Vec<Vec<u8>>)> {
    let policy = StorePolicy::new(3, 1024 * 1024)?;
    let memory = MemoryFileSystem::new();
    let mut store = IncidentStore::open(memory.clone(), ROOT, policy)?;
    let packages = [
        package_bytes(1, 16)?,
        package_bytes(2, 64)?,
        package_bytes(3, 128)?,
    ];
    for bytes in &packages {
        store.publish(bytes)?;
    }
    drop(store);
    Ok((memory, policy, packages.to_vec()))
}

fn assert_open_error_preserves_files(
    base: &MemoryFileSystem,
    policy: StorePolicy,
    expected_files: &BTreeMap<String, Vec<u8>>,
) -> TestResult {
    let handle = base.clone();
    assert!(IncidentStore::open(base.clone(), ROOT, policy).is_err());
    assert_eq!(snapshot_files(&handle, &root_path())?, *expected_files);
    Ok(())
}

#[test]
fn every_index_corruption_is_rejected_without_mutating_packages() -> TestResult {
    let (memory, policy, _packages) = seed_store()?;
    let root = root_path();
    let index = index_path(&root);
    let original = memory.raw_file(&index)?.ok_or("committed index missing")?;

    for prefix_len in 0..original.len() {
        let mutated = memory.fork()?;
        mutated.put_raw(
            &index,
            original.get(..prefix_len).ok_or("missing index prefix")?,
        )?;
        let expected = snapshot_files(&mutated, &root)?;
        assert_open_error_preserves_files(&mutated, policy, &expected)?;
    }

    for offset in 0..original.len() {
        for bit in 0_u32..8_u32 {
            let mutated_bytes = {
                let mut bytes = original.clone();
                let byte = bytes.get_mut(offset).ok_or("index flip byte missing")?;
                *byte ^= 1_u8.checked_shl(bit).ok_or("invalid bit shift")?;
                bytes
            };
            let mutated = memory.fork()?;
            mutated.put_raw(&index, &mutated_bytes)?;
            let expected = snapshot_files(&mutated, &root)?;
            assert_open_error_preserves_files(&mutated, policy, &expected)?;
        }
    }

    for offset in 0..=original.len() {
        let prefix = original
            .get(..offset)
            .ok_or("index insert prefix missing")?;
        let suffix = original
            .get(offset..)
            .ok_or("index insert suffix missing")?;
        for inserted in [0x00_u8, 0xff_u8] {
            let mut expanded = Vec::with_capacity(original.len().saturating_add(1));
            expanded.extend_from_slice(prefix);
            expanded.push(inserted);
            expanded.extend_from_slice(suffix);
            let mutated = memory.fork()?;
            mutated.put_raw(&index, &expanded)?;
            let expected = snapshot_files(&mutated, &root)?;
            assert_open_error_preserves_files(&mutated, policy, &expected)?;
        }
    }

    for offset in 0..original.len() {
        let prefix = original
            .get(..offset)
            .ok_or("index delete prefix missing")?;
        let suffix = original
            .get(offset.saturating_add(1)..)
            .ok_or("index delete suffix missing")?;
        let mut shortened = Vec::with_capacity(original.len().saturating_sub(1));
        shortened.extend_from_slice(prefix);
        shortened.extend_from_slice(suffix);
        let mutated = memory.fork()?;
        mutated.put_raw(&index, &shortened)?;
        let expected = snapshot_files(&mutated, &root)?;
        assert_open_error_preserves_files(&mutated, policy, &expected)?;
    }
    Ok(())
}

#[test]
fn every_tail_package_corruption_is_rejected_without_truncation_or_growth() -> TestResult {
    let (memory, policy, _packages) = seed_store()?;
    let root = root_path();
    let tail_path = package_path(&root, 3);
    let original = memory
        .raw_file(&tail_path)?
        .ok_or("committed tail package missing")?;

    for prefix_len in 0..original.len() {
        let mutated = memory.fork()?;
        mutated.put_raw(
            &tail_path,
            original.get(..prefix_len).ok_or("missing package prefix")?,
        )?;
        let expected = snapshot_files(&mutated, &root)?;
        assert_open_error_preserves_files(&mutated, policy, &expected)?;
    }

    for offset in 0..original.len() {
        for bit in 0_u32..8_u32 {
            let mut bytes = original.clone();
            let byte = bytes.get_mut(offset).ok_or("package flip byte missing")?;
            *byte ^= 1_u8.checked_shl(bit).ok_or("invalid package bit shift")?;
            let mutated = memory.fork()?;
            mutated.put_raw(&tail_path, &bytes)?;
            let expected = snapshot_files(&mutated, &root)?;
            assert_open_error_preserves_files(&mutated, policy, &expected)?;
        }
    }
    Ok(())
}

#[test]
fn missing_index_with_packages_fails_closed_and_repeated_open_is_stable() -> TestResult {
    let (memory, policy, packages) = seed_store()?;
    let root = root_path();
    let index = index_path(&root);
    memory.remove_raw(&index)?;
    let expected = snapshot_files(&memory, &root)?;
    assert!(expected.contains_key("incident-0000000000000001.sxbi"));
    assert!(expected.contains_key("incident-0000000000000003.sxbi"));

    for _ in 0..64 {
        assert!(matches!(
            IncidentStore::open(memory.clone(), ROOT, policy),
            Err(StoreError::IndexMissingWithPackages { package_files: 3 })
        ));
        assert_eq!(snapshot_files(&memory, &root)?, expected);
    }
    assert_eq!(
        memory.raw_file(&package_path(&root, 3))?,
        Some(packages[2].clone())
    );
    Ok(())
}
