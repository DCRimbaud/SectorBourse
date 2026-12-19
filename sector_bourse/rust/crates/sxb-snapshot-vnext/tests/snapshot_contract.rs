//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/tests/snapshot_contract.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   通过公开 API 验证确定性编码、save-reopen、旧块回收以及块/manifest 故障注入下的单边可见性。
//!
//! 边界与不变量：
//!   测试只使用内存字节端口和故障包装器，不访问文件系统、游戏存档、JNI 或现有生产持久化。
//!
//! 失败与恢复：
//!   每个故障点都必须能重新打开为旧完整快照或新完整快照；正常提交后无引用块必须被回收。
//!
//! 已知风险：
//!   本测试证明核心端口契约，不证明 Starsector PersistentData 对单 key 字符串或 map 的真实序列化行为。
//!
//! 最近修改：2026-12-19 21:12:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use sxb_snapshot_vnext::{
    encode_snapshot, MemorySnapshotStore, SnapshotBlobStore, SnapshotErrorKind, SnapshotLimits,
    SnapshotOptions, SnapshotRepository, CONTENT_KEY_PREFIX, DEFAULT_CHUNK_SIZE, MANIFEST_KEY,
};

const CHUNK_SIZE: u32 = 64;
const REPEATED_STATE_LEN: usize = 768;
const OVER_4M_LEN: usize = 4_300_000;

#[test]
fn deterministic_encoding_round_trips_and_exceeds_four_megabytes() -> Result<(), Box<dyn Error>> {
    let payload = vec![b'd'; 1_025];
    let options = SnapshotOptions::new(128);
    let first = encode_snapshot("core-build-2026.12", &payload, options)?;
    let second = encode_snapshot("core-build-2026.12", &payload, options)?;

    assert_eq!(first.manifest_bytes(), second.manifest_bytes());
    assert_eq!(first.blocks().len(), second.blocks().len());
    for (left, right) in first.blocks().iter().zip(second.blocks()) {
        assert_eq!(left.key(), right.key());
        assert_eq!(left.bytes(), right.bytes());
    }

    let over_four_megabytes = vec![0x5a; OVER_4M_LEN];
    let mut store = MemorySnapshotStore::new();
    let published = SnapshotRepository::publish(
        &mut store,
        "core-build-2026.12",
        &over_four_megabytes,
        SnapshotOptions::new(DEFAULT_CHUNK_SIZE),
    )?;
    assert!(published.cleanup().is_complete());
    assert_eq!(
        published.manifest().payload_len(),
        u64::try_from(OVER_4M_LEN)?
    );

    let opened = SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?;
    assert_eq!(opened.payload(), over_four_megabytes.as_slice());
    assert_eq!(opened.manifest().core_build_id(), "core-build-2026.12");
    Ok(())
}

#[test]
fn save_reopen_replaces_manifest_and_removes_unreferenced_blocks() -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = MemorySnapshotStore::new();

    let published_a = SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
    let old_keys: Vec<String> = published_a
        .manifest()
        .chunks()
        .iter()
        .map(|descriptor| descriptor.content_key())
        .collect();
    assert_eq!(
        store.len(),
        1_usize
            .checked_add(published_a.manifest().chunk_count())
            .ok_or("key count overflow")?
    );
    assert_eq!(
        SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?.payload(),
        state_a.as_slice()
    );

    let published_b = SnapshotRepository::publish(&mut store, "build-b", &state_b, options)?;
    let new_keys: Vec<String> = published_b
        .manifest()
        .chunks()
        .iter()
        .map(|descriptor| descriptor.content_key())
        .collect();
    assert!(published_b.cleanup().is_complete());
    assert_eq!(
        store.len(),
        1_usize
            .checked_add(published_b.manifest().chunk_count())
            .ok_or("key count overflow")?
    );
    for old_key in &old_keys {
        assert!(!new_keys.contains(old_key));
        assert!(store.value(old_key).is_none());
    }
    assert_eq!(
        SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?.payload(),
        state_b.as_slice()
    );
    Ok(())
}

#[test]
fn repeated_saves_keep_physical_key_count_bounded() -> Result<(), Box<dyn Error>> {
    let options = SnapshotOptions::new(128);
    let mut store = MemorySnapshotStore::new();

    for marker in *b"123456" {
        let state = vec![marker; REPEATED_STATE_LEN];
        let published = SnapshotRepository::publish(&mut store, "build-repeat", &state, options)?;
        let expected_keys = 1_usize
            .checked_add(published.manifest().chunk_count())
            .ok_or("expected key count overflow")?;
        assert_eq!(store.len(), expected_keys);
        assert!(published.cleanup().is_complete());
        assert_eq!(
            SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?.payload(),
            state.as_slice()
        );
    }

    assert!(store.value(MANIFEST_KEY).is_some());
    assert!(store
        .keys()?
        .iter()
        .all(|key| { key == MANIFEST_KEY || key.starts_with(CONTENT_KEY_PREFIX) }));
    Ok(())
}

#[test]
fn reopen_rejects_tampered_hash_truncation_unknown_version_and_missing_chunk(
) -> Result<(), Box<dyn Error>> {
    let state = vec![b'x'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published = SnapshotRepository::publish(&mut base, "build-reader", &state, options)?;
    let descriptor = published
        .manifest()
        .chunks()
        .first()
        .ok_or("manifest unexpectedly has no chunk")?
        .clone();
    let content_key = descriptor.content_key();

    let mut bad_hash = base.clone();
    let mut block_bytes = bad_hash
        .value(&content_key)
        .ok_or("published content block is missing")?
        .to_vec();
    let first_block_byte = block_bytes.first_mut().ok_or("content block is empty")?;
    *first_block_byte ^= 0xff;
    bad_hash.put(&content_key, &block_bytes)?;
    assert_eq!(
        SnapshotRepository::reopen(&mut bad_hash, SnapshotLimits::default())
            .err()
            .map(|failure| failure.kind()),
        Some(SnapshotErrorKind::ContentHashMismatch)
    );

    let mut missing_chunk = base.clone();
    missing_chunk.remove(&content_key)?;
    assert_eq!(
        SnapshotRepository::reopen(&mut missing_chunk, SnapshotLimits::default())
            .err()
            .map(|failure| failure.kind()),
        Some(SnapshotErrorKind::MissingChunk)
    );

    let manifest_bytes = base
        .value(MANIFEST_KEY)
        .ok_or("published manifest is missing")?
        .to_vec();

    let mut truncated = base.clone();
    let mut short_manifest = manifest_bytes.clone();
    let _ = short_manifest.pop();
    truncated.put(MANIFEST_KEY, &short_manifest)?;
    assert_eq!(
        SnapshotRepository::reopen(&mut truncated, SnapshotLimits::default())
            .err()
            .map(|failure| failure.kind()),
        Some(SnapshotErrorKind::Truncated)
    );

    let mut unknown_version = base.clone();
    let mut future_manifest = manifest_bytes;
    future_manifest
        .get_mut(8..12)
        .ok_or("schema version field is missing")?
        .copy_from_slice(&2_u32.to_be_bytes());
    unknown_version.put(MANIFEST_KEY, &future_manifest)?;
    assert_eq!(
        SnapshotRepository::reopen(&mut unknown_version, SnapshotLimits::default())
            .err()
            .map(|failure| failure.kind()),
        Some(SnapshotErrorKind::UnsupportedVersion)
    );
    Ok(())
}

#[test]
fn injected_block_and_manifest_failures_leave_old_snapshot_and_no_orphan_growth(
) -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published_a = SnapshotRepository::publish(&mut base, "build-a", &state_a, options)?;
    let old_keys: Vec<String> = published_a
        .manifest()
        .chunks()
        .iter()
        .map(|descriptor| descriptor.content_key())
        .collect();
    let planned_puts = published_a
        .manifest()
        .chunk_count()
        .checked_add(1)
        .ok_or("put count overflow")?;

    for failure_at in 1..=planned_puts {
        let mut fault_store = FaultStore::new(base.clone());
        fault_store.fail_put_at = Some(failure_at);
        let result = SnapshotRepository::publish(&mut fault_store, "build-b", &state_b, options);
        assert!(result.is_err());

        assert_eq!(
            SnapshotRepository::reopen(&mut fault_store, SnapshotLimits::default())?.payload(),
            state_a.as_slice()
        );
        assert_eq!(fault_store.len(), base.len());
        for key in &old_keys {
            assert!(fault_store.value(key).is_some());
        }
    }
    Ok(())
}

#[test]
fn ambiguous_manifest_write_is_confirmed_as_new_snapshot() -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published_a = SnapshotRepository::publish(&mut base, "build-a", &state_a, options)?;
    let manifest_put = published_a
        .manifest()
        .chunk_count()
        .checked_add(1)
        .ok_or("put count overflow")?;

    let mut fault_store = FaultStore::new(base);
    fault_store.ambiguous_put_at = Some(manifest_put);
    let published_b = SnapshotRepository::publish(&mut fault_store, "build-b", &state_b, options)?;
    assert!(published_b.cleanup().is_complete());
    assert_eq!(
        SnapshotRepository::reopen(&mut fault_store, SnapshotLimits::default())?.payload(),
        state_b.as_slice()
    );
    assert_eq!(
        fault_store.len(),
        1_usize
            .checked_add(published_b.manifest().chunk_count())
            .ok_or("key count overflow")?
    );
    Ok(())
}

#[test]
fn manifest_readback_fault_rolls_back_to_old_snapshot() -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published_a = SnapshotRepository::publish(&mut base, "build-a", &state_a, options)?;

    let mut fault_store = FaultStore::new(base.clone());
    fault_store.corrupt_manifest_after_next_put = true;
    let result = SnapshotRepository::publish(&mut fault_store, "build-b", &state_b, options);
    assert_eq!(
        result.err().map(|failure| failure.kind()),
        Some(SnapshotErrorKind::ReadbackMismatch)
    );
    assert_eq!(
        SnapshotRepository::reopen(&mut fault_store, SnapshotLimits::default())?.payload(),
        state_a.as_slice()
    );
    assert_eq!(fault_store.len(), base.len());
    assert_eq!(published_a.manifest().core_build_id(), "build-a");
    Ok(())
}

#[test]
fn cleanup_failure_keeps_new_snapshot_and_can_be_retried() -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published_a = SnapshotRepository::publish(&mut base, "build-a", &state_a, options)?;
    let blocked_key = published_a
        .manifest()
        .chunks()
        .first()
        .ok_or("manifest unexpectedly has no chunk")?
        .content_key();

    let mut fault_store = FaultStore::new(base);
    fault_store.fail_remove_key = Some(blocked_key.clone());
    let published_b = SnapshotRepository::publish(&mut fault_store, "build-b", &state_b, options)?;
    assert!(!published_b.cleanup().is_complete());
    assert_eq!(
        SnapshotRepository::reopen(&mut fault_store, SnapshotLimits::default())?.payload(),
        state_b.as_slice()
    );
    assert!(fault_store.value(&blocked_key).is_some());

    fault_store.fail_remove_key = None;
    let retried =
        SnapshotRepository::cleanup_unreferenced(&mut fault_store, published_b.manifest());
    assert!(retried.is_complete());
    assert!(retried
        .removed_block_keys()
        .iter()
        .any(|key| key == &blocked_key));
    assert!(fault_store.value(&blocked_key).is_none());
    assert_eq!(
        fault_store.len(),
        1_usize
            .checked_add(published_b.manifest().chunk_count())
            .ok_or("key count overflow")?
    );
    Ok(())
}

struct FaultStore {
    inner: MemorySnapshotStore,
    put_count: usize,
    fail_put_at: Option<usize>,
    ambiguous_put_at: Option<usize>,
    fail_remove_key: Option<String>,
    corrupt_manifest_after_next_put: bool,
    corrupt_manifest_reads_remaining: usize,
}

impl FaultStore {
    fn new(inner: MemorySnapshotStore) -> Self {
        Self {
            inner,
            put_count: 0,
            fail_put_at: None,
            ambiguous_put_at: None,
            fail_remove_key: None,
            corrupt_manifest_after_next_put: false,
            corrupt_manifest_reads_remaining: 0,
        }
    }

    fn len(&self) -> usize {
        self.inner.len()
    }

    fn value(&self, key: &str) -> Option<&[u8]> {
        self.inner.value(key)
    }
}

impl SnapshotBlobStore for FaultStore {
    fn keys(&mut self) -> Result<Vec<String>, String> {
        self.inner.keys()
    }

    fn get(&mut self, key: &str) -> Result<Option<Vec<u8>>, String> {
        let mut value = self.inner.get(key)?;
        if key == MANIFEST_KEY && self.corrupt_manifest_reads_remaining > 0 {
            self.corrupt_manifest_reads_remaining =
                self.corrupt_manifest_reads_remaining.saturating_sub(1);
            if let Some(bytes) = value.as_mut() {
                bytes.push(0);
            }
        }
        Ok(value)
    }

    fn put(&mut self, key: &str, value: &[u8]) -> Result<(), String> {
        self.put_count = self.put_count.saturating_add(1);
        if self.fail_put_at == Some(self.put_count) {
            return Err("injected put failure before apply".to_owned());
        }
        self.inner.put(key, value)?;
        if key == MANIFEST_KEY && self.corrupt_manifest_after_next_put {
            self.corrupt_manifest_after_next_put = false;
            self.corrupt_manifest_reads_remaining = 2;
        }
        if self.ambiguous_put_at == Some(self.put_count) {
            return Err("injected ambiguous put failure after apply".to_owned());
        }
        Ok(())
    }

    fn remove(&mut self, key: &str) -> Result<(), String> {
        if self.fail_remove_key.as_deref() == Some(key) {
            return Err("injected remove failure".to_owned());
        }
        self.inner.remove(key)
    }
}
