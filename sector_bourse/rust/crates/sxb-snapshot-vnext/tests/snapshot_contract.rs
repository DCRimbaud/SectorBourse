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
//! 最近修改：2026-12-19 22:18:27 +08:00
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::error::Error;
use std::io::{self, Read, Write};
use sxb_snapshot_vnext::{
    encode_snapshot, encode_snapshot_from_reader, encode_snapshot_stream, MemorySnapshotStore,
    SnapshotBlobStore, SnapshotErrorKind, SnapshotLimits, SnapshotOptions, SnapshotRepository,
    SnapshotStreamSink, CONTENT_KEY_PREFIX, DEFAULT_CHUNK_SIZE, MANIFEST_KEY,
};

const CHUNK_SIZE: u32 = 64;
const REPEATED_STATE_LEN: usize = 768;
const OVER_4M_LEN: usize = 4_300_000;
const MANIFEST_STATE_HASH_OFFSET: usize = 44;
const MANIFEST_CHECKSUM_LEN: usize = 32;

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
fn failed_content_readback_cleans_new_orphan_and_repeated_faults_do_not_grow_keys(
) -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published_a = SnapshotRepository::publish(&mut base, "build-a", &state_a, options)?;
    let expected_b = encode_snapshot("build-b", &state_b, options)?;
    let first_new_key = expected_b
        .blocks()
        .first()
        .ok_or("expected streamed snapshot has no content block")?
        .key()
        .to_owned();
    let initial_len = base.len();
    let mut fault_store = FaultStore::new(base);

    for _ in 0..8 {
        fault_store.arm_content_readback_fault();
        let failure = SnapshotRepository::publish(&mut fault_store, "build-b", &state_b, options)
            .err()
            .ok_or("injected readback failure unexpectedly published")?;

        assert_eq!(failure.kind(), SnapshotErrorKind::ReadbackMismatch);
        let cleanup = failure.cleanup_report();
        assert!(cleanup.is_complete());
        assert!(cleanup
            .removed_block_keys()
            .iter()
            .any(|key| key == &first_new_key));
        assert_eq!(fault_store.len(), initial_len);
        assert!(fault_store.value(&first_new_key).is_none());
        assert_eq!(
            SnapshotRepository::reopen(&mut fault_store, SnapshotLimits::default())?.payload(),
            state_a.as_slice()
        );
    }

    let published_b = SnapshotRepository::publish(&mut fault_store, "build-b", &state_b, options)?;
    assert!(published_b.cleanup().is_complete());
    assert_eq!(
        fault_store.len(),
        1_usize
            .checked_add(published_b.manifest().chunk_count())
            .ok_or("key count overflow")?
    );
    assert_eq!(
        SnapshotRepository::reopen(&mut fault_store, SnapshotLimits::default())?.payload(),
        state_b.as_slice()
    );
    assert_eq!(published_a.manifest().core_build_id(), "build-a");
    Ok(())
}

#[test]
fn existing_content_conflict_is_never_deleted_and_prior_new_blocks_are_cleaned(
) -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = MemorySnapshotStore::new();
    SnapshotRepository::publish(&mut store, "build-a", &state_a, options)?;
    let expected_b = encode_snapshot("build-b", &state_b, options)?;
    let first_new_key = expected_b
        .blocks()
        .first()
        .ok_or("first expected block is missing")?
        .key()
        .to_owned();
    let conflict_key = expected_b
        .blocks()
        .get(1)
        .ok_or("second expected block is missing")?
        .key()
        .to_owned();
    let conflict_bytes = b"preexisting conflicting content";
    store.put(&conflict_key, conflict_bytes)?;
    let initial_len = store.len();

    for _ in 0..4 {
        let failure = SnapshotRepository::publish(&mut store, "build-b", &state_b, options)
            .err()
            .ok_or("content collision unexpectedly published")?;
        assert_eq!(failure.kind(), SnapshotErrorKind::ContentCollision);
        let cleanup = failure.cleanup_report();
        assert!(cleanup.is_complete());
        assert!(cleanup
            .removed_block_keys()
            .iter()
            .any(|key| key == &first_new_key));
        assert!(!cleanup
            .removed_block_keys()
            .iter()
            .any(|key| key == &conflict_key));
        assert_eq!(store.value(&conflict_key), Some(conflict_bytes.as_slice()));
        assert_eq!(store.len(), initial_len);
        assert_eq!(
            SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?.payload(),
            state_a.as_slice()
        );
    }
    Ok(())
}

#[test]
fn orphan_cleanup_failure_is_reported_and_can_be_retried() -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published_a = SnapshotRepository::publish(&mut base, "build-a", &state_a, options)?;
    let expected_b = encode_snapshot("build-b", &state_b, options)?;
    let first_block = expected_b
        .blocks()
        .first()
        .ok_or("expected snapshot has no content block")?;
    let first_new_key = first_block.key().to_owned();
    let first_new_bytes = first_block.bytes().to_vec();

    let mut fault_store = FaultStore::new(base.clone());
    fault_store.arm_content_readback_fault();
    fault_store.fail_remove_key = Some(first_new_key.clone());
    let failure = SnapshotRepository::publish(&mut fault_store, "build-b", &state_b, options)
        .err()
        .ok_or("injected cleanup failure unexpectedly published")?;

    assert_eq!(failure.kind(), SnapshotErrorKind::ReadbackMismatch);
    let cleanup = failure.cleanup_report();
    assert!(!cleanup.is_complete());
    assert!(cleanup
        .failures()
        .iter()
        .any(|diagnostic| diagnostic.contains(&first_new_key)));
    assert_eq!(
        fault_store.value(&first_new_key),
        Some(first_new_bytes.as_slice())
    );
    assert_eq!(
        fault_store.len(),
        base.len().checked_add(1).ok_or("key count overflow")?
    );

    fault_store.fail_remove_key = None;
    let retried =
        SnapshotRepository::cleanup_unreferenced(&mut fault_store, published_a.manifest());
    assert!(retried.is_complete());
    assert!(retried
        .removed_block_keys()
        .iter()
        .any(|key| key == &first_new_key));
    assert_eq!(fault_store.len(), base.len());
    assert_eq!(
        SnapshotRepository::reopen(&mut fault_store, SnapshotLimits::default())?.payload(),
        state_a.as_slice()
    );
    Ok(())
}

#[test]
fn reader_failure_cleans_previously_written_blocks() -> Result<(), Box<dyn Error>> {
    let state_a = vec![b'a'; REPEATED_STATE_LEN];
    let state_b = vec![b'b'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    SnapshotRepository::publish(&mut base, "build-a", &state_a, options)?;
    let expected_b = encode_snapshot("build-b", &state_b, options)?;
    let expected_written_keys: Vec<String> = expected_b
        .blocks()
        .iter()
        .take(2)
        .map(|block| block.key().to_owned())
        .collect();
    let mut store = base.clone();

    let failure = SnapshotRepository::publish_from_reader(
        &mut store,
        "build-b",
        FailingReader {
            remaining: 128,
            byte: b'b',
        },
        options,
    )
    .err()
    .ok_or("injected source failure unexpectedly published")?;

    assert_eq!(failure.kind(), SnapshotErrorKind::SourceReadFailed);
    let cleanup = failure.cleanup_report();
    assert!(cleanup.is_complete());
    assert_eq!(
        cleanup.removed_block_keys(),
        expected_written_keys.as_slice()
    );
    assert_eq!(store.len(), base.len());
    assert_eq!(
        SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?.payload(),
        state_a.as_slice()
    );
    Ok(())
}

#[test]
fn streaming_encoding_matches_slice_keys_hashes_and_manifest() -> Result<(), Box<dyn Error>> {
    let payload: Vec<u8> = (0..1_025)
        .map(|index| b'a'.wrapping_add(u8::try_from(index % 26).unwrap_or(0)))
        .collect();
    let options = SnapshotOptions::new(128);
    let expected = encode_snapshot("core-stream", &payload, options)?;
    let from_reader =
        encode_snapshot_from_reader("core-stream", ShortReader::new(&payload, 7), options)?;

    assert_eq!(from_reader.manifest(), expected.manifest());
    assert_eq!(from_reader.manifest_bytes(), expected.manifest_bytes());
    assert_eq!(from_reader.blocks().len(), expected.blocks().len());
    for (actual, expected_block) in from_reader.blocks().iter().zip(expected.blocks()) {
        assert_eq!(actual.key(), expected_block.key());
        assert_eq!(actual.bytes(), expected_block.bytes());
        assert_eq!(actual.descriptor(), expected_block.descriptor());
    }

    let mut sink = RecordingSink::default();
    let streamed_manifest = encode_snapshot_stream(
        "core-stream",
        ShortReader::new(&payload, 5),
        options,
        &mut sink,
    )?;
    assert_eq!(streamed_manifest, *expected.manifest());
    assert_eq!(sink.manifest.as_deref(), Some(expected.manifest_bytes()));
    assert_eq!(sink.blocks.len(), expected.blocks().len());
    for ((key, bytes), expected_block) in sink.blocks.iter().zip(expected.blocks()) {
        assert_eq!(key, expected_block.key());
        assert_eq!(bytes.as_slice(), expected_block.bytes());
    }
    assert_eq!(sink.events.last().copied(), Some("manifest"));
    assert!(sink
        .events
        .iter()
        .take(expected.blocks().len())
        .all(|event| *event == "block"));

    let mut slice_store = MemorySnapshotStore::new();
    let published_slice =
        SnapshotRepository::publish(&mut slice_store, "core-stream", &payload, options)?;
    let mut reader_store = MemorySnapshotStore::new();
    let published_reader = SnapshotRepository::publish_from_reader(
        &mut reader_store,
        "core-stream",
        ShortReader::new(&payload, 3),
        options,
    )?;
    assert_eq!(slice_store, reader_store);
    assert_eq!(published_slice, published_reader);
    Ok(())
}

#[test]
fn streaming_reopen_writes_one_validated_chunk_at_a_time() -> Result<(), Box<dyn Error>> {
    let payload: Vec<u8> = (0..1_025)
        .map(|index| b'0'.wrapping_add(u8::try_from(index % 26).unwrap_or(0)))
        .collect();
    let options = SnapshotOptions::new(128);
    let mut store = MemorySnapshotStore::new();
    SnapshotRepository::publish_from_reader(
        &mut store,
        "core-stream-reader",
        ShortReader::new(&payload, 9),
        options,
    )?;
    let opened = SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?;
    let mut writer = RecordingWriter::default();

    let manifest =
        SnapshotRepository::reopen_to(&mut store, SnapshotLimits::default(), &mut writer)?;

    assert_eq!(&manifest, opened.manifest());
    assert_eq!(writer.bytes, payload);
    let mut expected_writes = Vec::new();
    for descriptor in manifest.chunks() {
        expected_writes.push(usize::try_from(descriptor.raw_len())?);
    }
    assert_eq!(writer.writes, expected_writes);
    Ok(())
}

#[test]
fn streaming_reopen_preserves_stable_block_manifest_and_checksum_errors(
) -> Result<(), Box<dyn Error>> {
    let state = vec![b'x'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut base = MemorySnapshotStore::new();
    let published = SnapshotRepository::publish(&mut base, "build-stream-errors", &state, options)?;
    let first_descriptor = published
        .manifest()
        .chunks()
        .first()
        .ok_or("published snapshot has no content block")?;
    let content_key = first_descriptor.content_key();
    let original_block = base
        .value(&content_key)
        .ok_or("published content block is missing")?
        .to_vec();

    let mut bad_hash = base.clone();
    let mut bad_hash_block = original_block.clone();
    let first_byte = bad_hash_block
        .first_mut()
        .ok_or("content block header is missing")?;
    *first_byte ^= 0xff;
    bad_hash.put(&content_key, &bad_hash_block)?;
    assert_eq!(
        reopen_to_error_kind(&mut bad_hash)?,
        SnapshotErrorKind::ContentHashMismatch
    );

    let mut truncated_block = base.clone();
    let mut short_block = original_block.clone();
    let _ = short_block.pop();
    truncated_block.put(&content_key, &short_block)?;
    assert_eq!(
        reopen_to_error_kind(&mut truncated_block)?,
        SnapshotErrorKind::Truncated
    );

    let mut trailing_block = base.clone();
    let mut long_block = original_block;
    long_block.push(0);
    trailing_block.put(&content_key, &long_block)?;
    assert_eq!(
        reopen_to_error_kind(&mut trailing_block)?,
        SnapshotErrorKind::InvalidContentBlock
    );

    let manifest_bytes = base
        .value(MANIFEST_KEY)
        .ok_or("published manifest is missing")?
        .to_vec();

    let mut truncated_manifest = base.clone();
    let mut short_manifest = manifest_bytes.clone();
    let _ = short_manifest.pop();
    truncated_manifest.put(MANIFEST_KEY, &short_manifest)?;
    assert_eq!(
        reopen_to_error_kind(&mut truncated_manifest)?,
        SnapshotErrorKind::Truncated
    );

    let mut trailing_manifest = base.clone();
    let mut long_manifest = manifest_bytes.clone();
    long_manifest.push(0);
    trailing_manifest.put(MANIFEST_KEY, &long_manifest)?;
    assert_eq!(
        reopen_to_error_kind(&mut trailing_manifest)?,
        SnapshotErrorKind::TrailingBytes
    );

    let mut bad_checksum = base.clone();
    let mut checksum_manifest = manifest_bytes.clone();
    let last = checksum_manifest
        .last_mut()
        .ok_or("manifest checksum is missing")?;
    *last ^= 0xff;
    bad_checksum.put(MANIFEST_KEY, &checksum_manifest)?;
    assert_eq!(
        reopen_to_error_kind(&mut bad_checksum)?,
        SnapshotErrorKind::ManifestHashMismatch
    );

    let mut wrong_state_hash = base.clone();
    let mut wrong_state_manifest = manifest_bytes;
    let state_hash_byte = wrong_state_manifest
        .get_mut(MANIFEST_STATE_HASH_OFFSET)
        .ok_or("manifest state hash is missing")?;
    *state_hash_byte ^= 0xff;
    refresh_manifest_checksum(&mut wrong_state_manifest)?;
    wrong_state_hash.put(MANIFEST_KEY, &wrong_state_manifest)?;
    let mut partial_output = Vec::new();
    let failure = SnapshotRepository::reopen_to(
        &mut wrong_state_hash,
        SnapshotLimits::default(),
        &mut partial_output,
    )
    .err()
    .ok_or("wrong state hash unexpectedly opened")?;
    assert_eq!(failure.kind(), SnapshotErrorKind::StateHashMismatch);
    assert_eq!(partial_output, state);
    Ok(())
}

#[test]
fn streaming_reopen_target_failure_is_stable_and_reports_partial_output(
) -> Result<(), Box<dyn Error>> {
    let state = vec![b'w'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let mut store = MemorySnapshotStore::new();
    let published = SnapshotRepository::publish(&mut store, "build-writer", &state, options)?;
    let first_raw_len = usize::try_from(
        published
            .manifest()
            .chunks()
            .first()
            .ok_or("published snapshot has no content block")?
            .raw_len(),
    )?;
    let mut writer = RecordingWriter::with_fail_after(1);

    let failure = SnapshotRepository::reopen_to(&mut store, SnapshotLimits::default(), &mut writer)
        .err()
        .ok_or("injected writer failure unexpectedly opened")?;

    assert_eq!(failure.kind(), SnapshotErrorKind::TargetWriteFailed);
    assert_eq!(writer.writes.len(), 1);
    assert_eq!(writer.writes.first().copied(), Some(first_raw_len));
    assert_eq!(writer.bytes.len(), first_raw_len);
    Ok(())
}

#[test]
fn streaming_encoder_reports_source_and_sink_failures() -> Result<(), Box<dyn Error>> {
    let state = vec![b's'; REPEATED_STATE_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);

    let mut source_sink = RecordingSink::default();
    let source_failure = encode_snapshot_stream(
        "build-source-fail",
        FailingReader {
            remaining: 128,
            byte: b's',
        },
        options,
        &mut source_sink,
    )
    .err()
    .ok_or("injected source failure unexpectedly encoded")?;
    assert_eq!(source_failure.kind(), SnapshotErrorKind::SourceReadFailed);
    assert_eq!(source_sink.blocks.len(), 2);
    assert!(source_sink.manifest.is_none());

    let mut rejecting_sink = RejectingSink::default();
    let sink_failure = encode_snapshot_stream(
        "build-sink-fail",
        ShortReader::new(&state, 17),
        options,
        &mut rejecting_sink,
    )
    .err()
    .ok_or("injected sink failure unexpectedly encoded")?;
    assert_eq!(sink_failure.kind(), SnapshotErrorKind::TargetWriteFailed);
    assert_eq!(rejecting_sink.blocks, 1);
    assert!(!rejecting_sink.manifest_written);
    Ok(())
}

#[test]
fn streaming_manifest_limit_bounds_descriptors_before_they_are_emitted(
) -> Result<(), Box<dyn Error>> {
    const CORE_BUILD_ID: &str = "manifest-limit";
    let base_len = 76_usize
        .checked_add(CORE_BUILD_ID.len())
        .and_then(|value| value.checked_add(MANIFEST_CHECKSUM_LEN))
        .ok_or("manifest base length overflow")?;
    let descriptor_bytes = 44_usize
        .checked_mul(2)
        .ok_or("descriptor length overflow")?;
    let two_block_manifest_len = base_len
        .checked_add(descriptor_bytes)
        .ok_or("manifest length overflow")?;
    let options = SnapshotOptions::new(CHUNK_SIZE)
        .with_limits(SnapshotLimits::default().with_max_manifest_bytes(two_block_manifest_len));
    let state = vec![b'm'; 256];
    let mut sink = RecordingSink::default();

    let failure = encode_snapshot_stream(
        CORE_BUILD_ID,
        ShortReader::new(&state, 13),
        options,
        &mut sink,
    )
    .err()
    .ok_or("oversized descriptor set unexpectedly encoded")?;

    assert_eq!(failure.kind(), SnapshotErrorKind::LimitExceeded);
    assert_eq!(sink.blocks.len(), 2);
    assert!(sink.manifest.is_none());

    let four_descriptor_bytes = 44_usize
        .checked_mul(4)
        .ok_or("descriptor length overflow")?;
    let sufficient_manifest_len = base_len
        .checked_add(four_descriptor_bytes)
        .ok_or("manifest length overflow")?;
    let mut sufficient_sink = RecordingSink::default();
    let manifest = encode_snapshot_stream(
        CORE_BUILD_ID,
        ShortReader::new(&state, 13),
        options.with_limits(
            SnapshotLimits::default().with_max_manifest_bytes(sufficient_manifest_len),
        ),
        &mut sufficient_sink,
    )?;
    assert_eq!(manifest.chunk_count(), 4);
    assert_eq!(sufficient_sink.blocks.len(), 4);
    Ok(())
}

#[test]
fn default_limits_have_no_total_state_cap_but_keep_configured_resource_bounds(
) -> Result<(), Box<dyn Error>> {
    let payload = vec![b'l'; 129];
    let limits = SnapshotLimits::default();

    assert_eq!(limits.max_payload_bytes(), u64::MAX);
    assert_eq!(limits.payload_limit(), None);
    assert_eq!(limits.max_compressed_payload_bytes(), u64::MAX);
    assert_eq!(limits.compressed_payload_limit(), None);
    assert_eq!(limits.max_chunk_count(), u32::MAX);
    assert_eq!(limits.chunk_count_limit(), None);
    assert_eq!(limits.max_chunk_size(), 16_777_216);

    let payload_limited = encode_snapshot(
        "build-limits",
        &payload,
        SnapshotOptions::new(64).with_limits(limits.with_max_payload_bytes(128)),
    )
    .err()
    .ok_or("payload cap was not enforced")?;
    assert_eq!(payload_limited.kind(), SnapshotErrorKind::LimitExceeded);

    let compressed_limited = encode_snapshot(
        "build-limits",
        &payload,
        SnapshotOptions::new(64).with_limits(limits.with_max_compressed_payload_bytes(1)),
    )
    .err()
    .ok_or("compressed payload cap was not enforced")?;
    assert_eq!(compressed_limited.kind(), SnapshotErrorKind::LimitExceeded);

    let count_limited = encode_snapshot(
        "build-limits",
        &payload,
        SnapshotOptions::new(64).with_limits(limits.with_max_chunk_count(2)),
    )
    .err()
    .ok_or("chunk count cap was not enforced")?;
    assert_eq!(count_limited.kind(), SnapshotErrorKind::LimitExceeded);

    let chunk_limited = encode_snapshot(
        "build-limits",
        &payload,
        SnapshotOptions::new(64).with_limits(limits.with_max_chunk_size(32)),
    )
    .err()
    .ok_or("chunk resource cap was not enforced")?;
    assert_eq!(chunk_limited.kind(), SnapshotErrorKind::LimitExceeded);

    let restored_limits = limits
        .with_max_payload_bytes(16)
        .with_max_compressed_payload_bytes(1)
        .with_max_chunk_count(1)
        .without_total_limits();
    assert_eq!(restored_limits.payload_limit(), None);
    assert_eq!(restored_limits.compressed_payload_limit(), None);
    assert_eq!(restored_limits.chunk_count_limit(), None);
    let encoded = encode_snapshot(
        "build-limits",
        &payload,
        SnapshotOptions::new(64).with_limits(restored_limits),
    )?;
    assert_eq!(encoded.manifest().chunk_count(), 3);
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

fn reopen_to_error_kind(
    store: &mut MemorySnapshotStore,
) -> Result<SnapshotErrorKind, Box<dyn Error>> {
    let mut output = Vec::new();
    match SnapshotRepository::reopen_to(store, SnapshotLimits::default(), &mut output) {
        Ok(_) => Err("corrupted snapshot unexpectedly opened".into()),
        Err(failure) => Ok(failure.kind()),
    }
}

fn refresh_manifest_checksum(bytes: &mut [u8]) -> Result<(), Box<dyn Error>> {
    let body_len = bytes
        .len()
        .checked_sub(MANIFEST_CHECKSUM_LEN)
        .ok_or("manifest is shorter than checksum")?;
    let checksum = Sha256::digest(bytes.get(..body_len).ok_or("manifest body is missing")?);
    let target = bytes
        .get_mut(body_len..)
        .ok_or("manifest checksum range is missing")?;
    target.copy_from_slice(checksum.as_slice());
    Ok(())
}

struct ShortReader<'a> {
    bytes: &'a [u8],
    offset: usize,
    max_read: usize,
}

impl<'a> ShortReader<'a> {
    const fn new(bytes: &'a [u8], max_read: usize) -> Self {
        Self {
            bytes,
            offset: 0,
            max_read,
        }
    }
}

impl Read for ShortReader<'_> {
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        let remaining = self.bytes.len().saturating_sub(self.offset);
        let take = remaining.min(self.max_read).min(buffer.len());
        if take == 0 {
            return Ok(0);
        }
        let source = self
            .bytes
            .get(self.offset..self.offset.saturating_add(take))
            .ok_or_else(|| io::Error::other("short reader range missing"))?;
        let target = buffer
            .get_mut(..take)
            .ok_or_else(|| io::Error::other("short reader target missing"))?;
        target.copy_from_slice(source);
        self.offset = self.offset.saturating_add(take);
        Ok(take)
    }
}

struct FailingReader {
    remaining: usize,
    byte: u8,
}

impl Read for FailingReader {
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        if self.remaining == 0 {
            return Err(io::Error::other("injected source read failure"));
        }
        let take = self.remaining.min(buffer.len());
        if take == 0 {
            return Ok(0);
        }
        let target = buffer
            .get_mut(..take)
            .ok_or_else(|| io::Error::other("failing reader target missing"))?;
        target.fill(self.byte);
        self.remaining = self.remaining.saturating_sub(take);
        Ok(take)
    }
}

#[derive(Default)]
struct RecordingSink {
    blocks: Vec<(String, Vec<u8>)>,
    manifest: Option<Vec<u8>>,
    events: Vec<&'static str>,
}

impl SnapshotStreamSink for RecordingSink {
    fn write_content_block(&mut self, key: &str, bytes: &[u8]) -> Result<(), String> {
        if self.manifest.is_some() {
            return Err("content block arrived after manifest".to_owned());
        }
        self.events.push("block");
        self.blocks.push((key.to_owned(), bytes.to_vec()));
        Ok(())
    }

    fn write_manifest(&mut self, bytes: &[u8]) -> Result<(), String> {
        self.events.push("manifest");
        self.manifest = Some(bytes.to_vec());
        Ok(())
    }
}

#[derive(Default)]
struct RejectingSink {
    blocks: usize,
    manifest_written: bool,
}

impl SnapshotStreamSink for RejectingSink {
    fn write_content_block(&mut self, _key: &str, _bytes: &[u8]) -> Result<(), String> {
        if self.blocks >= 1 {
            return Err("injected sink rejection".to_owned());
        }
        self.blocks = self.blocks.saturating_add(1);
        Ok(())
    }

    fn write_manifest(&mut self, _bytes: &[u8]) -> Result<(), String> {
        self.manifest_written = true;
        Ok(())
    }
}

#[derive(Default)]
struct RecordingWriter {
    bytes: Vec<u8>,
    writes: Vec<usize>,
    fail_after_writes: Option<usize>,
}

impl RecordingWriter {
    const fn with_fail_after(write_count: usize) -> Self {
        Self {
            bytes: Vec::new(),
            writes: Vec::new(),
            fail_after_writes: Some(write_count),
        }
    }
}

impl Write for RecordingWriter {
    fn write(&mut self, buffer: &[u8]) -> io::Result<usize> {
        if self.fail_after_writes == Some(self.writes.len()) {
            return Err(io::Error::other("injected target write failure"));
        }
        self.bytes.extend_from_slice(buffer);
        self.writes.push(buffer.len());
        Ok(buffer.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

struct FaultStore {
    inner: MemorySnapshotStore,
    put_count: usize,
    fail_put_at: Option<usize>,
    ambiguous_put_at: Option<usize>,
    fail_remove_key: Option<String>,
    corrupt_manifest_after_next_put: bool,
    corrupt_manifest_reads_remaining: usize,
    arm_content_readback_fault: bool,
    corrupt_content_key: Option<String>,
    corrupt_content_reads_remaining: usize,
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
            arm_content_readback_fault: false,
            corrupt_content_key: None,
            corrupt_content_reads_remaining: 0,
        }
    }

    fn arm_content_readback_fault(&mut self) {
        self.arm_content_readback_fault = true;
        self.corrupt_content_key = None;
        self.corrupt_content_reads_remaining = 0;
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
        if self.corrupt_content_reads_remaining > 0
            && self.corrupt_content_key.as_deref() == Some(key)
        {
            self.corrupt_content_reads_remaining =
                self.corrupt_content_reads_remaining.saturating_sub(1);
            let bytes = value
                .as_mut()
                .ok_or_else(|| "injected content readback key disappeared".to_owned())?;
            if let Some(last) = bytes.last_mut() {
                *last ^= 0x5a;
            } else {
                bytes.push(1);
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
        if self.arm_content_readback_fault && key.starts_with(CONTENT_KEY_PREFIX) {
            self.arm_content_readback_fault = false;
            self.corrupt_content_key = Some(key.to_owned());
            self.corrupt_content_reads_remaining = 2;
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
