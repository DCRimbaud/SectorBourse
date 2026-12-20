//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/tests/corruption_properties.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   通过公开编码与仓库 API 对 manifest、content block 和内存键值存储执行固定 seed 损坏变异，
//!   并对字段、键、块顺序、块集合、超限声明和压缩边界提供定向回归。
//!
//! 边界与不变量：
//!   测试只操作内存字节，不访问文件、游戏存档、JNI 或共享文档；资源配置上限只用于验证损坏声明或
//!   调用方显式资源边界，不把合法业务状态总量拒绝解释为成功。
//!
//! 失败与恢复：
//!   每个负例都捕获 panic 并断言精确稳定类别或 fail-closed 错误，且损坏输入不得返回旧状态或新状态；
//!   定向变体会同步刷新外层校验和或内容哈希，使更深层的长度、顺序、版本和解压检查独立暴露。
//!
//! 已知风险：
//!   本测试证明内存端口上的损坏拒绝与有界解压契约，不替代真实 PersistentData、存储并发或宿主闭环验证。
//!
//! 最近修改：2026-12-20 16:20:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::any::Any;
use std::error::Error;
use std::panic::{self, AssertUnwindSafe};
use sxb_snapshot_vnext::{
    encode_snapshot, EncodedSnapshot, MemorySnapshotStore, SnapshotBlobStore, SnapshotErrorKind,
    SnapshotLimits, SnapshotManifest, SnapshotOptions, SnapshotRepository, CONTENT_KEY_PREFIX,
    MANIFEST_KEY,
};

type TestResult<T> = Result<T, Box<dyn Error>>;

const CORE_BUILD_ID: &str = "corruption-core-v1";
const CHUNK_SIZE: u32 = 64;
const PAYLOAD_LEN: usize = 320;
const FIXED_SEED: u64 = 0x5342_5658_4352_5007;
const MANIFEST_BATCH_SEED: u64 = FIXED_SEED ^ 0x4d41_4e49_4645_5354;
const BLOCK_BATCH_SEED: u64 = FIXED_SEED ^ 0x424c_4f43_4b4d_5554;
const KEY_MOVE_SEED: u64 = FIXED_SEED ^ 0x4b45_594d_4f56_4531;
const MANIFEST_BATCH_CASES: usize = 192;
const BLOCK_BATCH_CASES: usize = 256;
const KEY_MOVE_CASES: usize = 64;

const MANIFEST_FIXED_HEADER_LEN: usize = 76;
const MANIFEST_CHECKSUM_LEN: usize = 32;
const CHUNK_DESCRIPTOR_LEN: usize = 44;
const CONTENT_HEADER_LEN: usize = 24;
const CONTENT_HEADER_LEN_U32: u32 = 24;

const OFF_MANIFEST_MAGIC: usize = 0;
const OFF_MANIFEST_SCHEMA_VERSION: usize = 8;
const OFF_MANIFEST_FLAGS: usize = 12;
const OFF_MANIFEST_CORE_BUILD_ID_LEN: usize = 16;
const OFF_MANIFEST_CODEC_ID: usize = 18;
const OFF_MANIFEST_COMPRESSION_LEVEL: usize = 19;
const OFF_MANIFEST_PAYLOAD_LEN: usize = 20;
const OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN: usize = 28;
const OFF_MANIFEST_CHUNK_SIZE: usize = 36;
const OFF_MANIFEST_CHUNK_COUNT: usize = 40;
const OFF_MANIFEST_STATE_SHA256: usize = 44;
const OFF_DESCRIPTOR_INDEX: usize = 0;
const OFF_DESCRIPTOR_RAW_LEN: usize = 4;
const OFF_DESCRIPTOR_ENCODED_LEN: usize = 8;
const OFF_DESCRIPTOR_SHA256: usize = 12;

const OFF_CONTENT_MAGIC: usize = 0;
const OFF_CONTENT_SCHEMA_VERSION: usize = 8;
const OFF_CONTENT_INDEX: usize = 12;
const OFF_CONTENT_RAW_LEN: usize = 16;
const OFF_CONTENT_COMPRESSED_LEN: usize = 20;

struct Fixture {
    payload: Vec<u8>,
    encoded: EncodedSnapshot,
    store: MemorySnapshotStore,
}

impl Fixture {
    fn new() -> TestResult<Self> {
        let payload = vec![b'q'; PAYLOAD_LEN];
        let encoded = encode_snapshot(CORE_BUILD_ID, &payload, SnapshotOptions::new(CHUNK_SIZE))?;
        if encoded.blocks().len() != 5 {
            return Err(format!(
                "fixture expected 5 content blocks, got {}",
                encoded.blocks().len()
            )
            .into());
        }
        let store = store_from_encoded(&encoded)?;
        Ok(Self {
            payload,
            encoded,
            store,
        })
    }
}

enum ObservedOutcome {
    Accepted,
    Rejected(SnapshotErrorKind),
    Panicked(String),
}

struct DeterministicRng {
    state: u64,
}

impl DeterministicRng {
    const fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn bounded(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        let Ok(upper_u64) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(upper_u64) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }

    fn next_byte(&mut self) -> u8 {
        u8::try_from(self.next_u64() & 0xff).unwrap_or(0)
    }

    fn next_nonzero_byte(&mut self) -> u8 {
        u8::try_from((self.next_u64() & 0xff) | 1).unwrap_or(1)
    }
}

#[test]
fn manifest_rejects_every_truncation_and_single_bit_flip_without_panicking() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let manifest = fixture.encoded.manifest_bytes();

    for end in 0..manifest.len() {
        let truncated = manifest
            .get(..end)
            .ok_or("truncation boundary escaped manifest bytes")?;
        assert_manifest_rejected(
            &format!("manifest/truncate/end={end}"),
            truncated,
            SnapshotErrorKind::Truncated,
        )?;
    }

    for offset in 0..manifest.len() {
        for bit in 0..8 {
            let mut mutated = manifest.to_vec();
            flip_bit(&mut mutated, offset, bit)?;
            let case = format!("manifest/single-bit-flip/offset={offset}/bit={bit}");
            if offset >= MANIFEST_FIXED_HEADER_LEN {
                assert_manifest_rejected(&case, &mutated, SnapshotErrorKind::ManifestHashMismatch)?;
            } else {
                assert_manifest_rejected_any(&case, &mutated)?;
            }
        }
    }
    Ok(())
}

#[test]
fn manifest_rejects_every_insertion_and_deletion_without_panicking() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let manifest = fixture.encoded.manifest_bytes();

    for position in 0..=manifest.len() {
        let mut inserted = manifest.to_vec();
        inserted.insert(position, 0xa5);
        let case = format!("manifest/insert/position={position}/byte=0xa5");
        if position >= MANIFEST_FIXED_HEADER_LEN {
            assert_manifest_rejected(&case, &inserted, SnapshotErrorKind::TrailingBytes)?;
        } else {
            assert_manifest_rejected_any(&case, &inserted)?;
        }
    }

    for position in 0..manifest.len() {
        let mut deleted = manifest.to_vec();
        let _ = deleted.remove(position);
        let case = format!("manifest/delete/position={position}");
        if position >= MANIFEST_FIXED_HEADER_LEN {
            assert_manifest_rejected(&case, &deleted, SnapshotErrorKind::Truncated)?;
        } else {
            assert_manifest_rejected_any(&case, &deleted)?;
        }
    }
    Ok(())
}

#[test]
fn content_blocks_reject_every_truncation_bit_flip_insertion_and_deletion() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let mut store = fixture.store.clone();

    for (block_index, block) in fixture.encoded.blocks().iter().enumerate() {
        let key = block.key();
        let original = block.bytes();

        for end in 0..original.len() {
            let truncated = original
                .get(..end)
                .ok_or("truncation boundary escaped content block bytes")?;
            assert_block_mutation_rejected(
                &mut store,
                key,
                original,
                truncated,
                &format!("block/{block_index}/truncate/end={end}"),
                SnapshotErrorKind::Truncated,
            )?;
        }

        for offset in 0..original.len() {
            for bit in 0..8 {
                let mut mutated = original.to_vec();
                flip_bit(&mut mutated, offset, bit)?;
                assert_block_mutation_rejected(
                    &mut store,
                    key,
                    original,
                    &mutated,
                    &format!("block/{block_index}/bit-flip/offset={offset}/bit={bit}"),
                    SnapshotErrorKind::ContentHashMismatch,
                )?;
            }
        }

        for position in 0..=original.len() {
            let mut mutated = original.to_vec();
            mutated.insert(position, 0x5a);
            assert_block_mutation_rejected(
                &mut store,
                key,
                original,
                &mutated,
                &format!("block/{block_index}/insert/position={position}"),
                SnapshotErrorKind::InvalidContentBlock,
            )?;
        }

        for position in 0..original.len() {
            let mut mutated = original.to_vec();
            let _ = mutated.remove(position);
            assert_block_mutation_rejected(
                &mut store,
                key,
                original,
                &mutated,
                &format!("block/{block_index}/delete/position={position}"),
                SnapshotErrorKind::Truncated,
            )?;
        }
    }

    let opened = SnapshotRepository::reopen(&mut store, SnapshotLimits::default())?;
    assert_eq!(opened.payload(), fixture.payload.as_slice());
    Ok(())
}

#[test]
fn fixed_seed_store_mutations_return_exact_fail_closed_errors() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let manifest = fixture.encoded.manifest_bytes();
    let manifest_tail_len = manifest
        .len()
        .checked_sub(MANIFEST_FIXED_HEADER_LEN)
        .ok_or("manifest is shorter than fixed header")?;

    let mut manifest_rng = DeterministicRng::new(MANIFEST_BATCH_SEED);
    for case_index in 0..MANIFEST_BATCH_CASES {
        let offset = MANIFEST_FIXED_HEADER_LEN
            .checked_add(manifest_rng.bounded(manifest_tail_len))
            .ok_or("manifest mutation offset overflowed")?;
        let operation = manifest_rng.bounded(4);
        let mut mutated = manifest.to_vec();
        let (operation_name, expected) = match operation {
            0 => {
                flip_bit(&mut mutated, offset, manifest_rng.bounded(8))?;
                ("bit-flip", SnapshotErrorKind::ManifestHashMismatch)
            }
            1 => {
                replace_with_random_byte(&mut mutated, offset, &mut manifest_rng)?;
                ("replace", SnapshotErrorKind::ManifestHashMismatch)
            }
            2 => {
                mutated.insert(offset, manifest_rng.next_byte());
                ("insert", SnapshotErrorKind::TrailingBytes)
            }
            3 => {
                let _ = mutated.remove(offset);
                ("delete", SnapshotErrorKind::Truncated)
            }
            _ => return Err("manifest mutation operation escaped bounded range".into()),
        };

        let mut store = fixture.store.clone();
        store.put(MANIFEST_KEY, &mutated)?;
        assert_reopen_rejected(
            &format!(
                "fixed-seed/manifest/seed={MANIFEST_BATCH_SEED:#018x}/case={case_index}/operation={operation_name}/offset={offset}"
            ),
            &mut store,
            expected,
        )?;
    }

    let blocks = fixture.encoded.blocks();
    let mut block_rng = DeterministicRng::new(BLOCK_BATCH_SEED);
    for case_index in 0..BLOCK_BATCH_CASES {
        let block_index = block_rng.bounded(blocks.len());
        let block = blocks
            .get(block_index)
            .ok_or("fixed-seed block index escaped encoded blocks")?;
        let original = block.bytes();
        let offset = block_rng.bounded(original.len());
        let operation = block_rng.bounded(4);
        let mut mutated = original.to_vec();
        let (operation_name, expected) = match operation {
            0 => {
                flip_bit(&mut mutated, offset, block_rng.bounded(8))?;
                ("bit-flip", SnapshotErrorKind::ContentHashMismatch)
            }
            1 => {
                replace_with_random_byte(&mut mutated, offset, &mut block_rng)?;
                ("replace", SnapshotErrorKind::ContentHashMismatch)
            }
            2 => {
                let upper = mutated
                    .len()
                    .checked_add(1)
                    .ok_or("block insertion range overflowed")?;
                mutated.insert(block_rng.bounded(upper), block_rng.next_byte());
                ("insert", SnapshotErrorKind::InvalidContentBlock)
            }
            3 => {
                let _ = mutated.remove(block_rng.bounded(mutated.len()));
                ("delete", SnapshotErrorKind::Truncated)
            }
            _ => return Err("block mutation operation escaped bounded range".into()),
        };

        let mut store = fixture.store.clone();
        store.put(block.key(), &mutated)?;
        assert_reopen_rejected(
            &format!(
                "fixed-seed/block/seed={BLOCK_BATCH_SEED:#018x}/case={case_index}/operation={operation_name}/block={block_index}/offset={offset}"
            ),
            &mut store,
            expected,
        )?;
    }

    let mut key_rng = DeterministicRng::new(KEY_MOVE_SEED);
    for case_index in 0..KEY_MOVE_CASES {
        let block_index = key_rng.bounded(blocks.len());
        let block = blocks
            .get(block_index)
            .ok_or("key-move block index escaped encoded blocks")?;
        let mut store = fixture.store.clone();
        store.remove(block.key())?;
        let wrong_key = format!("{CONTENT_KEY_PREFIX}unreferenced-{case_index:04x}");
        store.put(&wrong_key, block.bytes())?;
        assert_reopen_rejected(
            &format!(
                "fixed-seed/key-move/seed={KEY_MOVE_SEED:#018x}/case={case_index}/block={block_index}"
            ),
            &mut store,
            SnapshotErrorKind::MissingChunk,
        )?;
    }

    let opened = SnapshotRepository::reopen(&mut fixture.store.clone(), SnapshotLimits::default())?;
    assert_eq!(opened.payload(), fixture.payload.as_slice());
    Ok(())
}

#[test]
fn manifest_header_length_hash_and_version_errors_are_exact() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let encoded = &fixture.encoded;
    let original = encoded.manifest();

    let bad_magic = altered_manifest(encoded, true, |bytes| {
        write_bytes(bytes, OFF_MANIFEST_MAGIC, b"X")
    })?;
    assert_manifest_rejected(
        "manifest/magic",
        &bad_magic,
        SnapshotErrorKind::InvalidManifest,
    )?;

    let unknown_version = altered_manifest(encoded, true, |bytes| {
        write_u32(bytes, OFF_MANIFEST_SCHEMA_VERSION, 2)
    })?;
    assert_manifest_rejected(
        "manifest/unknown-version",
        &unknown_version,
        SnapshotErrorKind::UnsupportedVersion,
    )?;

    let bad_flags = altered_manifest(encoded, true, |bytes| {
        write_u32(bytes, OFF_MANIFEST_FLAGS, 1)
    })?;
    assert_manifest_rejected(
        "manifest/flags",
        &bad_flags,
        SnapshotErrorKind::InvalidManifest,
    )?;

    let empty_core_build_id = altered_manifest(encoded, true, |bytes| {
        write_u16(bytes, OFF_MANIFEST_CORE_BUILD_ID_LEN, 0)
    })?;
    assert_manifest_rejected(
        "manifest/core-build-id-empty",
        &empty_core_build_id,
        SnapshotErrorKind::InvalidCoreBuildId,
    )?;

    let oversized_core_build_id_len = altered_manifest(encoded, true, |bytes| {
        let too_long = u16::try_from(
            SnapshotLimits::default()
                .max_core_build_id_bytes()
                .checked_add(1)
                .ok_or("coreBuildId limit overflowed")?,
        )?;
        write_u16(bytes, OFF_MANIFEST_CORE_BUILD_ID_LEN, too_long)
    })?;
    assert_manifest_rejected(
        "manifest/core-build-id-over-limit",
        &oversized_core_build_id_len,
        SnapshotErrorKind::LimitExceeded,
    )?;

    let bad_codec = altered_manifest(encoded, true, |bytes| {
        write_bytes(bytes, OFF_MANIFEST_CODEC_ID, &[2])
    })?;
    assert_manifest_rejected(
        "manifest/codec",
        &bad_codec,
        SnapshotErrorKind::UnsupportedCompression,
    )?;

    let bad_level = altered_manifest(encoded, true, |bytes| {
        write_bytes(bytes, OFF_MANIFEST_COMPRESSION_LEVEL, &[2])
    })?;
    assert_manifest_rejected(
        "manifest/compression-level",
        &bad_level,
        SnapshotErrorKind::UnsupportedCompression,
    )?;

    let bad_core_build_id = altered_manifest(encoded, true, |bytes| {
        let offset = MANIFEST_FIXED_HEADER_LEN
            .checked_add(
                original
                    .core_build_id()
                    .len()
                    .checked_sub(1)
                    .ok_or("coreBuildId is unexpectedly empty")?,
            )
            .ok_or("last coreBuildId offset overflowed")?;
        write_bytes(bytes, offset, b" ")
    })?;
    assert_manifest_rejected(
        "manifest/core-build-id-visible-ascii",
        &bad_core_build_id,
        SnapshotErrorKind::InvalidCoreBuildId,
    )?;

    let payload_plus_one = original
        .payload_len()
        .checked_add(1)
        .ok_or("payload length overflowed")?;
    let bad_payload_len = altered_manifest(encoded, true, |bytes| {
        write_u64(bytes, OFF_MANIFEST_PAYLOAD_LEN, payload_plus_one)
    })?;
    assert_manifest_rejected(
        "manifest/payload-length",
        &bad_payload_len,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let compressed_plus_one = original
        .compressed_payload_len()
        .checked_add(1)
        .ok_or("compressed payload length overflowed")?;
    let bad_compressed_len = altered_manifest(encoded, true, |bytes| {
        write_u64(
            bytes,
            OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN,
            compressed_plus_one,
        )
    })?;
    assert_manifest_rejected(
        "manifest/compressed-payload-length",
        &bad_compressed_len,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let bad_chunk_size = altered_manifest(encoded, true, |bytes| {
        let changed = original
            .chunk_size()
            .checked_add(1)
            .ok_or("chunk size overflowed")?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_SIZE, changed)
    })?;
    assert_manifest_rejected(
        "manifest/chunk-size",
        &bad_chunk_size,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let bad_chunk_count = altered_manifest(encoded, true, |bytes| {
        let changed = u32::try_from(original.chunk_count())?
            .checked_add(1)
            .ok_or("chunk count overflowed")?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_COUNT, changed)
    })?;
    assert_manifest_rejected(
        "manifest/chunk-count",
        &bad_chunk_count,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let mut bad_checksum = encoded.manifest_bytes().to_vec();
    let last_offset = bad_checksum
        .len()
        .checked_sub(1)
        .ok_or("manifest checksum is missing")?;
    flip_bit(&mut bad_checksum, last_offset, 0)?;
    assert_manifest_rejected(
        "manifest/checksum",
        &bad_checksum,
        SnapshotErrorKind::ManifestHashMismatch,
    )?;

    let original_state_hash = original.state_sha256();
    let replacement = original_state_hash[0] ^ 0xff;
    let bad_state_hash = altered_manifest(encoded, true, |bytes| {
        write_bytes(bytes, OFF_MANIFEST_STATE_SHA256, &[replacement])
    })?;
    let decoded_bad_state_hash = SnapshotManifest::decode(&bad_state_hash)?;
    assert_ne!(decoded_bad_state_hash.state_sha256(), original_state_hash);
    let mut bad_state_store = fixture.store.clone();
    bad_state_store.put(MANIFEST_KEY, &bad_state_hash)?;
    assert_reopen_rejected(
        "manifest/state-sha256",
        &mut bad_state_store,
        SnapshotErrorKind::StateHashMismatch,
    )?;

    Ok(())
}

#[test]
fn resource_limits_reject_corrupt_declarations_at_exact_boundaries() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let encoded = &fixture.encoded;
    let manifest = encoded.manifest();
    let base_limits = SnapshotLimits::default();

    let payload_limit = base_limits.with_max_payload_bytes(manifest.payload_len());
    assert_eq!(
        &SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), payload_limit)?,
        manifest
    );
    let payload_plus_one = manifest
        .payload_len()
        .checked_add(1)
        .ok_or("payload length overflowed")?;
    let oversized_payload = altered_manifest(encoded, true, |bytes| {
        write_u64(bytes, OFF_MANIFEST_PAYLOAD_LEN, payload_plus_one)
    })?;
    assert_manifest_rejected_with_limits(
        "limits/payload-plus-one",
        &oversized_payload,
        payload_limit,
        SnapshotErrorKind::LimitExceeded,
    )?;

    let compressed_limit =
        base_limits.with_max_compressed_payload_bytes(manifest.compressed_payload_len());
    assert_eq!(
        &SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), compressed_limit)?,
        manifest
    );
    let compressed_plus_one = manifest
        .compressed_payload_len()
        .checked_add(1)
        .ok_or("compressed payload length overflowed")?;
    let oversized_compressed = altered_manifest(encoded, true, |bytes| {
        write_u64(
            bytes,
            OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN,
            compressed_plus_one,
        )
    })?;
    assert_manifest_rejected_with_limits(
        "limits/compressed-plus-one",
        &oversized_compressed,
        compressed_limit,
        SnapshotErrorKind::LimitExceeded,
    )?;

    let chunk_size_limit = base_limits.with_max_chunk_size(manifest.chunk_size());
    assert_eq!(
        &SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), chunk_size_limit)?,
        manifest
    );
    let oversized_chunk_size = altered_manifest(encoded, true, |bytes| {
        let changed = manifest
            .chunk_size()
            .checked_add(1)
            .ok_or("chunk size overflowed")?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_SIZE, changed)
    })?;
    assert_manifest_rejected_with_limits(
        "limits/chunk-size-plus-one",
        &oversized_chunk_size,
        chunk_size_limit,
        SnapshotErrorKind::LimitExceeded,
    )?;

    let chunk_count = u32::try_from(manifest.chunk_count())?;
    let chunk_count_limit = base_limits.with_max_chunk_count(chunk_count);
    assert_eq!(
        &SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), chunk_count_limit)?,
        manifest
    );
    let oversized_chunk_count = altered_manifest(encoded, true, |bytes| {
        let changed = chunk_count.checked_add(1).ok_or("chunk count overflowed")?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_COUNT, changed)
    })?;
    assert_manifest_rejected_with_limits(
        "limits/chunk-count-plus-one",
        &oversized_chunk_count,
        chunk_count_limit,
        SnapshotErrorKind::LimitExceeded,
    )?;

    let core_build_id_len = manifest.core_build_id().len();
    let core_build_id_limit = base_limits.with_max_core_build_id_bytes(core_build_id_len);
    assert_eq!(
        &SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), core_build_id_limit)?,
        manifest
    );
    let smaller_core_build_id_limit = core_build_id_limit.with_max_core_build_id_bytes(
        core_build_id_len
            .checked_sub(1)
            .ok_or("coreBuildId length is zero")?,
    );
    assert_eq!(
        SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), smaller_core_build_id_limit)
            .err()
            .map(|failure| failure.kind()),
        Some(SnapshotErrorKind::LimitExceeded)
    );

    let manifest_len = encoded.manifest_bytes().len();
    let manifest_limit = base_limits.with_max_manifest_bytes(manifest_len);
    assert_eq!(
        &SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), manifest_limit)?,
        manifest
    );
    let smaller_manifest_limit = manifest_limit.with_max_manifest_bytes(
        manifest_len
            .checked_sub(1)
            .ok_or("manifest length is zero")?,
    );
    assert_eq!(
        SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), smaller_manifest_limit)
            .err()
            .map(|failure| failure.kind()),
        Some(SnapshotErrorKind::LimitExceeded)
    );

    let max_encoded_len = manifest
        .chunks()
        .iter()
        .map(|descriptor| descriptor.encoded_len())
        .max()
        .ok_or("manifest has no descriptors")?;
    let encoded_block_limit = base_limits.with_max_encoded_block_bytes(max_encoded_len);
    assert_eq!(
        &SnapshotManifest::decode_with_limits(encoded.manifest_bytes(), encoded_block_limit)?,
        manifest
    );
    let first_descriptor = descriptor_offset(encoded, 0, OFF_DESCRIPTOR_ENCODED_LEN)?;
    let oversized_encoded_len = altered_manifest(encoded, true, |bytes| {
        write_u32(
            bytes,
            first_descriptor,
            max_encoded_len
                .checked_add(1)
                .ok_or("encoded block length overflowed")?,
        )
    })?;
    assert_manifest_rejected_with_limits(
        "limits/encoded-block-plus-one",
        &oversized_encoded_len,
        encoded_block_limit,
        SnapshotErrorKind::LimitExceeded,
    )?;

    Ok(())
}

#[test]
fn oversized_declarations_reject_before_unbounded_allocation() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let encoded = &fixture.encoded;

    // 该声明会把 44 字节描述符扩展到约 189 GB（约 176 GiB）；实现必须在分配向量前按实际输入长度拒绝。
    let huge_consistent = altered_manifest(encoded, true, |bytes| {
        write_u64(bytes, OFF_MANIFEST_PAYLOAD_LEN, u64::from(u32::MAX))?;
        write_u64(bytes, OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN, u64::MAX)?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_SIZE, 1)?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_COUNT, u32::MAX)?;
        Ok(())
    })?;
    assert_manifest_rejected(
        "oversized/consistent-huge-descriptor-set",
        &huge_consistent,
        SnapshotErrorKind::Truncated,
    )?;

    let count_overflows_protocol = altered_manifest(encoded, true, |bytes| {
        write_u64(bytes, OFF_MANIFEST_PAYLOAD_LEN, u64::MAX)?;
        write_u64(bytes, OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN, u64::MAX)?;
        write_u32(
            bytes,
            OFF_MANIFEST_CHUNK_SIZE,
            SnapshotLimits::default().max_chunk_size(),
        )?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_COUNT, u32::MAX)?;
        Ok(())
    })?;
    assert_manifest_rejected(
        "oversized/chunk-count-over-u32",
        &count_overflows_protocol,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let huge_payload = altered_manifest(encoded, true, |bytes| {
        write_u64(bytes, OFF_MANIFEST_PAYLOAD_LEN, u64::MAX)?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_SIZE, 1)?;
        write_u32(bytes, OFF_MANIFEST_CHUNK_COUNT, u32::MAX)?;
        Ok(())
    })?;
    assert_manifest_rejected(
        "oversized/payload-count-mismatch",
        &huge_payload,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let payload_limited = SnapshotLimits::default().with_max_payload_bytes(1_024);
    assert_manifest_rejected_with_limits(
        "oversized/payload-before-descriptor",
        &huge_payload,
        payload_limited,
        SnapshotErrorKind::LimitExceeded,
    )?;

    let compressed_limited = SnapshotLimits::default()
        .with_max_compressed_payload_bytes(encoded.manifest().compressed_payload_len());
    let huge_compressed = altered_manifest(encoded, true, |bytes| {
        write_u64(bytes, OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN, u64::MAX)
    })?;
    assert_manifest_rejected_with_limits(
        "oversized/compressed-before-descriptor",
        &huge_compressed,
        compressed_limited,
        SnapshotErrorKind::LimitExceeded,
    )?;

    Ok(())
}

#[test]
fn manifest_descriptor_order_duplicates_lengths_and_hashes_are_exact() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let encoded = &fixture.encoded;
    let manifest = encoded.manifest_bytes();
    let first_start = descriptor_offset(encoded, 0, 0)?;
    let second_start = descriptor_offset(encoded, 1, 0)?;
    let first_end = first_start
        .checked_add(CHUNK_DESCRIPTOR_LEN)
        .ok_or("first descriptor end overflowed")?;
    let second_end = second_start
        .checked_add(CHUNK_DESCRIPTOR_LEN)
        .ok_or("second descriptor end overflowed")?;
    let first_descriptor = manifest
        .get(first_start..first_end)
        .ok_or("first descriptor is missing")?
        .to_vec();
    let second_descriptor = manifest
        .get(second_start..second_end)
        .ok_or("second descriptor is missing")?
        .to_vec();

    let reordered = altered_manifest(encoded, true, |bytes| {
        write_bytes(bytes, first_start, &second_descriptor)?;
        write_bytes(bytes, second_start, &first_descriptor)
    })?;
    assert_manifest_rejected(
        "descriptor/reordered",
        &reordered,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let first_index = read_u32(manifest, first_start)?;
    let duplicate_index = altered_manifest(encoded, true, |bytes| {
        write_u32(
            bytes,
            second_start
                .checked_add(OFF_DESCRIPTOR_INDEX)
                .ok_or("second descriptor index offset overflowed")?,
            first_index,
        )
    })?;
    assert_manifest_rejected(
        "descriptor/duplicate-index",
        &duplicate_index,
        SnapshotErrorKind::DuplicateChunk,
    )?;

    let first_sha_offset = first_start
        .checked_add(OFF_DESCRIPTOR_SHA256)
        .ok_or("first descriptor hash offset overflowed")?;
    let first_sha_end = first_sha_offset
        .checked_add(32)
        .ok_or("first descriptor hash end overflowed")?;
    let first_sha = manifest
        .get(first_sha_offset..first_sha_end)
        .ok_or("first descriptor hash is missing")?
        .to_vec();
    let second_sha_offset = second_start
        .checked_add(OFF_DESCRIPTOR_SHA256)
        .ok_or("second descriptor hash offset overflowed")?;
    let duplicate_hash = altered_manifest(encoded, true, |bytes| {
        write_bytes(bytes, second_sha_offset, &first_sha)
    })?;
    assert_manifest_rejected(
        "descriptor/duplicate-hash",
        &duplicate_hash,
        SnapshotErrorKind::DuplicateChunk,
    )?;

    let noncontiguous_index = altered_manifest(encoded, true, |bytes| {
        write_u32(
            bytes,
            first_start
                .checked_add(OFF_DESCRIPTOR_INDEX)
                .ok_or("first descriptor index offset overflowed")?,
            7,
        )
    })?;
    assert_manifest_rejected(
        "descriptor/noncontiguous-index",
        &noncontiguous_index,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let first_raw_len = read_u32(
        manifest,
        first_start
            .checked_add(OFF_DESCRIPTOR_RAW_LEN)
            .ok_or("first descriptor raw length offset overflowed")?,
    )?;
    let bad_raw_len = altered_manifest(encoded, true, |bytes| {
        write_u32(
            bytes,
            first_start
                .checked_add(OFF_DESCRIPTOR_RAW_LEN)
                .ok_or("first descriptor raw length offset overflowed")?,
            first_raw_len
                .checked_sub(1)
                .ok_or("first descriptor raw length is zero")?,
        )
    })?;
    assert_manifest_rejected(
        "descriptor/raw-length",
        &bad_raw_len,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let header_only_encoded_len = altered_manifest(encoded, true, |bytes| {
        write_u32(
            bytes,
            first_start
                .checked_add(OFF_DESCRIPTOR_ENCODED_LEN)
                .ok_or("first descriptor encoded length offset overflowed")?,
            CONTENT_HEADER_LEN_U32,
        )
    })?;
    assert_manifest_rejected(
        "descriptor/encoded-length-without-compressed-payload",
        &header_only_encoded_len,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let oversized_encoded_len = altered_manifest(encoded, true, |bytes| {
        write_u32(
            bytes,
            first_start
                .checked_add(OFF_DESCRIPTOR_ENCODED_LEN)
                .ok_or("first descriptor encoded length offset overflowed")?,
            u32::MAX,
        )
    })?;
    assert_manifest_rejected(
        "descriptor/encoded-length-over-default-limit",
        &oversized_encoded_len,
        SnapshotErrorKind::LimitExceeded,
    )?;

    let payload_plus_one = encoded
        .manifest()
        .payload_len()
        .checked_add(1)
        .ok_or("payload length overflowed")?;
    let payload_mismatch = altered_manifest(encoded, true, |bytes| {
        write_u64(bytes, OFF_MANIFEST_PAYLOAD_LEN, payload_plus_one)
    })?;
    assert_manifest_rejected(
        "descriptor/payload-length-mismatch",
        &payload_mismatch,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let compressed_plus_one = encoded
        .manifest()
        .compressed_payload_len()
        .checked_add(1)
        .ok_or("compressed payload length overflowed")?;
    let compressed_mismatch = altered_manifest(encoded, true, |bytes| {
        write_u64(
            bytes,
            OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN,
            compressed_plus_one,
        )
    })?;
    assert_manifest_rejected(
        "descriptor/compressed-length-mismatch",
        &compressed_mismatch,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let fake_digest: [u8; 32] = Sha256::digest(b"not the published first block").into();
    let changed_descriptor_hash = altered_manifest(encoded, true, |bytes| {
        write_bytes(
            bytes,
            first_start
                .checked_add(OFF_DESCRIPTOR_SHA256)
                .ok_or("first descriptor hash offset overflowed")?,
            &fake_digest,
        )
    })?;
    let decoded = SnapshotManifest::decode(&changed_descriptor_hash)?;
    let decoded_first = decoded
        .chunks()
        .first()
        .ok_or("decoded manifest has no first descriptor")?;
    let original_first = encoded
        .manifest()
        .chunks()
        .first()
        .ok_or("fixture manifest has no first descriptor")?;
    assert_ne!(decoded_first.sha256(), original_first.sha256());

    let mut missing_new_key_store = fixture.store.clone();
    missing_new_key_store.put(MANIFEST_KEY, &changed_descriptor_hash)?;
    assert_reopen_rejected(
        "descriptor/hash-change-new-key-missing",
        &mut missing_new_key_store,
        SnapshotErrorKind::MissingChunk,
    )?;

    let fake_key = format!("{CONTENT_KEY_PREFIX}{}", lower_hex(&fake_digest));
    let original_first_block = encoded
        .blocks()
        .first()
        .ok_or("fixture has no first encoded block")?;
    let mut wrong_block_store = fixture.store.clone();
    wrong_block_store.put(MANIFEST_KEY, &changed_descriptor_hash)?;
    wrong_block_store.put(&fake_key, original_first_block.bytes())?;
    assert_reopen_rejected(
        "descriptor/hash-change-wrong-block",
        &mut wrong_block_store,
        SnapshotErrorKind::ContentHashMismatch,
    )?;

    Ok(())
}

#[test]
fn rehashed_content_blocks_still_fail_header_length_and_decompression_checks() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let original = fixture
        .encoded
        .blocks()
        .first()
        .ok_or("fixture has no first content block")?
        .bytes();
    let original_raw_len = read_u32(original, OFF_CONTENT_RAW_LEN)?;
    let original_compressed_len = read_u32(original, OFF_CONTENT_COMPRESSED_LEN)?;

    let mut bad_magic = original.to_vec();
    flip_bit(&mut bad_magic, OFF_CONTENT_MAGIC, 0)?;
    let mut store = store_with_rehashed_first_block(&fixture, &bad_magic)?;
    assert_reopen_rejected(
        "content-rehashed/magic",
        &mut store,
        SnapshotErrorKind::InvalidContentBlock,
    )?;

    let mut bad_version = original.to_vec();
    write_u32(&mut bad_version, OFF_CONTENT_SCHEMA_VERSION, 2)?;
    let mut store = store_with_rehashed_first_block(&fixture, &bad_version)?;
    assert_reopen_rejected(
        "content-rehashed/unknown-version",
        &mut store,
        SnapshotErrorKind::UnsupportedVersion,
    )?;

    let mut bad_index = original.to_vec();
    write_u32(&mut bad_index, OFF_CONTENT_INDEX, u32::MAX)?;
    let mut store = store_with_rehashed_first_block(&fixture, &bad_index)?;
    assert_reopen_rejected(
        "content-rehashed/index",
        &mut store,
        SnapshotErrorKind::InvalidContentBlock,
    )?;

    let mut bad_raw_len = original.to_vec();
    write_u32(
        &mut bad_raw_len,
        OFF_CONTENT_RAW_LEN,
        original_raw_len
            .checked_sub(1)
            .ok_or("content raw length is zero")?,
    )?;
    let mut store = store_with_rehashed_first_block(&fixture, &bad_raw_len)?;
    assert_reopen_rejected(
        "content-rehashed/raw-length",
        &mut store,
        SnapshotErrorKind::InvalidContentBlock,
    )?;

    let mut bad_compressed_len = original.to_vec();
    write_u32(
        &mut bad_compressed_len,
        OFF_CONTENT_COMPRESSED_LEN,
        original_compressed_len
            .checked_add(1)
            .ok_or("content compressed length overflowed")?,
    )?;
    let mut store = store_with_rehashed_first_block(&fixture, &bad_compressed_len)?;
    assert_reopen_rejected(
        "content-rehashed/compressed-length",
        &mut store,
        SnapshotErrorKind::InvalidContentBlock,
    )?;

    let mut corrupt_compressed = original.to_vec();
    let first_compressed_byte = corrupt_compressed
        .get_mut(CONTENT_HEADER_LEN)
        .ok_or("content compressed payload is missing")?;
    *first_compressed_byte ^= 0xff;
    let mut store = store_with_rehashed_first_block(&fixture, &corrupt_compressed)?;
    assert_reopen_rejected(
        "content-rehashed/corrupt-zstd-frame",
        &mut store,
        SnapshotErrorKind::DecompressionFailed,
    )?;

    let mut trailing = original.to_vec();
    trailing.push(0x7f);
    let mut store = store_with_rehashed_first_block(&fixture, &trailing)?;
    assert_reopen_rejected(
        "content-rehashed/extra-compressed-byte",
        &mut store,
        SnapshotErrorKind::InvalidContentBlock,
    )?;

    let mut shortened = original.to_vec();
    let _ = shortened
        .pop()
        .ok_or("content compressed payload is empty")?;
    let mut store = store_with_rehashed_first_block(&fixture, &shortened)?;
    assert_reopen_rejected(
        "content-rehashed/deleted-compressed-byte",
        &mut store,
        SnapshotErrorKind::InvalidContentBlock,
    )?;

    let larger_output = encode_snapshot(CORE_BUILD_ID, &[0_u8; 128], SnapshotOptions::new(128))?;
    let larger_block = larger_output
        .blocks()
        .first()
        .ok_or("larger-output fixture has no block")?;
    let larger_compressed = larger_block
        .bytes()
        .get(CONTENT_HEADER_LEN..)
        .ok_or("larger-output compressed payload is missing")?;
    let mut expands_past_declared_len = original
        .get(..CONTENT_HEADER_LEN)
        .ok_or("original content header is missing")?
        .to_vec();
    write_u32(
        &mut expands_past_declared_len,
        OFF_CONTENT_COMPRESSED_LEN,
        u32::try_from(larger_compressed.len())?,
    )?;
    expands_past_declared_len.extend_from_slice(larger_compressed);
    let mut store = store_with_rehashed_first_block(&fixture, &expands_past_declared_len)?;
    assert_reopen_rejected(
        "content-rehashed/decompression-exceeds-raw-len",
        &mut store,
        SnapshotErrorKind::DecompressionFailed,
    )?;

    let smaller_output = encode_snapshot(CORE_BUILD_ID, &[0_u8; 32], SnapshotOptions::new(32))?;
    let smaller_block = smaller_output
        .blocks()
        .first()
        .ok_or("smaller-output fixture has no block")?;
    let smaller_compressed = smaller_block
        .bytes()
        .get(CONTENT_HEADER_LEN..)
        .ok_or("smaller-output compressed payload is missing")?;
    let mut decompresses_too_short = original
        .get(..CONTENT_HEADER_LEN)
        .ok_or("original content header is missing")?
        .to_vec();
    write_u32(
        &mut decompresses_too_short,
        OFF_CONTENT_COMPRESSED_LEN,
        u32::try_from(smaller_compressed.len())?,
    )?;
    decompresses_too_short.extend_from_slice(smaller_compressed);
    let mut store = store_with_rehashed_first_block(&fixture, &decompresses_too_short)?;
    assert_reopen_rejected(
        "content-rehashed/decompression-shorter-than-raw-len",
        &mut store,
        SnapshotErrorKind::PayloadLengthMismatch,
    )?;

    Ok(())
}

#[test]
fn manifest_block_key_missing_duplicate_order_and_extra_blocks_fail_closed() -> TestResult<()> {
    let fixture = Fixture::new()?;
    let first_block = fixture
        .encoded
        .blocks()
        .first()
        .ok_or("fixture has no first block")?;
    let second_block = fixture
        .encoded
        .blocks()
        .get(1)
        .ok_or("fixture has no second block")?;
    assert_eq!(first_block.bytes().len(), second_block.bytes().len());

    let mut moved_manifest = fixture.store.clone();
    let manifest_bytes = moved_manifest
        .value(MANIFEST_KEY)
        .ok_or("published manifest is missing")?
        .to_vec();
    moved_manifest.remove(MANIFEST_KEY)?;
    moved_manifest.put(&format!("{MANIFEST_KEY}.previous"), &manifest_bytes)?;
    assert_reopen_rejected(
        "keys/manifest-moved",
        &mut moved_manifest,
        SnapshotErrorKind::MissingManifest,
    )?;

    let mut moved_block = fixture.store.clone();
    moved_block.remove(first_block.key())?;
    let wrong_key = format!("{CONTENT_KEY_PREFIX}wrong-block-key");
    assert_ne!(wrong_key, first_block.key());
    moved_block.put(&wrong_key, first_block.bytes())?;
    assert_reopen_rejected(
        "keys/block-moved",
        &mut moved_block,
        SnapshotErrorKind::MissingChunk,
    )?;

    let mut missing_block = fixture.store.clone();
    missing_block.remove(second_block.key())?;
    assert_reopen_rejected(
        "blocks/missing",
        &mut missing_block,
        SnapshotErrorKind::MissingChunk,
    )?;

    let mut duplicate_block = fixture.store.clone();
    duplicate_block.remove(second_block.key())?;
    duplicate_block.put(second_block.key(), first_block.bytes())?;
    assert_reopen_rejected(
        "blocks/duplicate-at-second-slot",
        &mut duplicate_block,
        SnapshotErrorKind::ContentHashMismatch,
    )?;

    let mut swapped_blocks = fixture.store.clone();
    swapped_blocks.put(first_block.key(), second_block.bytes())?;
    swapped_blocks.put(second_block.key(), first_block.bytes())?;
    assert_reopen_rejected(
        "blocks/swapped-physical-order",
        &mut swapped_blocks,
        SnapshotErrorKind::ContentHashMismatch,
    )?;

    let original_manifest = fixture.encoded.manifest_bytes();
    let checksum_offset = original_manifest
        .len()
        .checked_sub(MANIFEST_CHECKSUM_LEN)
        .ok_or("manifest checksum offset underflowed")?;
    let first_descriptor = original_manifest
        .get(
            descriptor_offset(&fixture.encoded, 0, 0)?
                ..descriptor_offset(&fixture.encoded, 0, CHUNK_DESCRIPTOR_LEN)?,
        )
        .ok_or("first descriptor is missing")?;
    let mut extra_descriptor = Vec::with_capacity(
        original_manifest
            .len()
            .checked_add(CHUNK_DESCRIPTOR_LEN)
            .ok_or("extra descriptor capacity overflowed")?,
    );
    extra_descriptor.extend_from_slice(
        original_manifest
            .get(..checksum_offset)
            .ok_or("manifest body is missing")?,
    );
    extra_descriptor.extend_from_slice(first_descriptor);
    extra_descriptor.extend_from_slice(
        original_manifest
            .get(checksum_offset..)
            .ok_or("manifest checksum is missing")?,
    );
    let original_count = u32::try_from(fixture.encoded.manifest().chunk_count())?;
    write_u32(
        &mut extra_descriptor,
        OFF_MANIFEST_CHUNK_COUNT,
        original_count
            .checked_add(1)
            .ok_or("extra descriptor count overflowed")?,
    )?;
    refresh_manifest_checksum(&mut extra_descriptor)?;
    assert_manifest_rejected(
        "blocks/extra-descriptor",
        &extra_descriptor,
        SnapshotErrorKind::InvalidDeclaration,
    )?;

    let extended_payload_len = PAYLOAD_LEN
        .checked_add(usize::try_from(CHUNK_SIZE)?)
        .ok_or("extended payload length overflowed")?;
    let extended_payload = vec![b'q'; extended_payload_len];
    let extended = encode_snapshot(
        CORE_BUILD_ID,
        &extended_payload,
        SnapshotOptions::new(CHUNK_SIZE),
    )?;
    for ordinal in 0..fixture.encoded.manifest().chunk_count() {
        let original = fixture
            .encoded
            .manifest()
            .chunks()
            .get(ordinal)
            .ok_or("original descriptor is missing")?;
        let extension = extended
            .manifest()
            .chunks()
            .get(ordinal)
            .ok_or("extended descriptor is missing")?;
        assert_eq!(original, extension);
    }
    let extra_block = extended
        .blocks()
        .get(fixture.encoded.manifest().chunk_count())
        .ok_or("extended snapshot has no extra block")?;
    let mut forged_extra_store = fixture.store.clone();
    forged_extra_store.put(extra_block.key(), extra_block.bytes())?;
    let mut forged_extra_manifest = extended.manifest_bytes().to_vec();
    let original_state_hash = fixture.encoded.manifest().state_sha256();
    write_bytes(
        &mut forged_extra_manifest,
        OFF_MANIFEST_STATE_SHA256,
        &original_state_hash,
    )?;
    refresh_manifest_checksum(&mut forged_extra_manifest)?;
    forged_extra_store.put(MANIFEST_KEY, &forged_extra_manifest)?;
    assert_reopen_rejected(
        "blocks/extra-valid-block-with-stale-state-hash",
        &mut forged_extra_store,
        SnapshotErrorKind::StateHashMismatch,
    )?;

    let mut orphan_cannot_substitute = fixture.store.clone();
    orphan_cannot_substitute.remove(first_block.key())?;
    let orphan_key = format!("{CONTENT_KEY_PREFIX}orphan-corrupt-block");
    orphan_cannot_substitute.put(&orphan_key, b"corrupt unreferenced block")?;
    assert_reopen_rejected(
        "blocks/orphan-cannot-replace-missing",
        &mut orphan_cannot_substitute,
        SnapshotErrorKind::MissingChunk,
    )?;
    let report = SnapshotRepository::cleanup_unreferenced(
        &mut orphan_cannot_substitute,
        fixture.encoded.manifest(),
    );
    assert!(report.is_complete());
    assert_eq!(
        report.removed_block_keys(),
        std::slice::from_ref(&orphan_key)
    );
    assert!(orphan_cannot_substitute.value(&orphan_key).is_none());
    assert_reopen_rejected(
        "blocks/cleanup-does-not-hide-missing-reference",
        &mut orphan_cannot_substitute,
        SnapshotErrorKind::MissingChunk,
    )?;

    let opened = SnapshotRepository::reopen(&mut fixture.store.clone(), SnapshotLimits::default())?;
    assert_eq!(opened.payload(), fixture.payload.as_slice());
    Ok(())
}

#[test]
fn corruption_never_falls_back_to_old_snapshot_or_mutates_store() -> TestResult<()> {
    let old_payload = vec![b'a'; PAYLOAD_LEN];
    let current_payload = vec![b'c'; PAYLOAD_LEN];
    let replacement_payload = vec![b'r'; PAYLOAD_LEN];
    let options = SnapshotOptions::new(CHUNK_SIZE);
    let old_encoded = encode_snapshot(CORE_BUILD_ID, &old_payload, options)?;
    let current_encoded = encode_snapshot(CORE_BUILD_ID, &current_payload, options)?;
    assert_ne!(old_payload, current_payload);

    let mut current_store = MemorySnapshotStore::new();
    let published =
        SnapshotRepository::publish(&mut current_store, CORE_BUILD_ID, &current_payload, options)?;
    assert!(published.cleanup().is_complete());
    assert_eq!(published.manifest(), current_encoded.manifest());

    let mut bad_block_store = current_store.clone();
    for old_block in old_encoded.blocks() {
        bad_block_store.put(old_block.key(), old_block.bytes())?;
    }
    let current_first = current_encoded
        .blocks()
        .first()
        .ok_or("current snapshot has no first block")?;
    let mut bad_block = current_first.bytes().to_vec();
    flip_bit(&mut bad_block, 0, 0)?;
    bad_block_store.put(current_first.key(), &bad_block)?;
    let bad_block_before = bad_block_store.clone();
    assert_reopen_rejected(
        "fallback/current-block-corrupt-with-old-blocks",
        &mut bad_block_store,
        SnapshotErrorKind::ContentHashMismatch,
    )?;
    assert_eq!(bad_block_store, bad_block_before);

    let mut bad_manifest_store = current_store.clone();
    for old_block in old_encoded.blocks() {
        bad_manifest_store.put(old_block.key(), old_block.bytes())?;
    }
    let mut bad_manifest = current_encoded.manifest_bytes().to_vec();
    let last_offset = bad_manifest
        .len()
        .checked_sub(1)
        .ok_or("current manifest checksum is missing")?;
    flip_bit(&mut bad_manifest, last_offset, 0)?;
    bad_manifest_store.put(MANIFEST_KEY, &bad_manifest)?;
    let before_reopen = bad_manifest_store.clone();
    assert_reopen_rejected(
        "fallback/current-manifest-corrupt-with-old-blocks",
        &mut bad_manifest_store,
        SnapshotErrorKind::ManifestHashMismatch,
    )?;
    assert_eq!(bad_manifest_store, before_reopen);

    let before_publish = bad_manifest_store.clone();
    let publish_failure = SnapshotRepository::publish(
        &mut bad_manifest_store,
        "replacement-build",
        &replacement_payload,
        options,
    )
    .err()
    .ok_or("publish unexpectedly replaced a corrupt manifest")?;
    assert_eq!(
        publish_failure.kind(),
        SnapshotErrorKind::ManifestHashMismatch
    );
    assert_eq!(bad_manifest_store, before_publish);

    let mut missing_manifest_store = current_store.clone();
    for old_block in old_encoded.blocks() {
        missing_manifest_store.put(old_block.key(), old_block.bytes())?;
    }
    missing_manifest_store.put(
        &format!("{MANIFEST_KEY}.previous"),
        old_encoded.manifest_bytes(),
    )?;
    missing_manifest_store.remove(MANIFEST_KEY)?;
    let missing_before = missing_manifest_store.clone();
    assert_reopen_rejected(
        "fallback/missing-current-manifest-old-copy-present",
        &mut missing_manifest_store,
        SnapshotErrorKind::MissingManifest,
    )?;
    assert_eq!(missing_manifest_store, missing_before);

    Ok(())
}

fn store_from_encoded(encoded: &EncodedSnapshot) -> TestResult<MemorySnapshotStore> {
    let mut store = MemorySnapshotStore::new();
    store.put(MANIFEST_KEY, encoded.manifest_bytes())?;
    for block in encoded.blocks() {
        store.put(block.key(), block.bytes())?;
    }
    Ok(store)
}

fn store_with_rehashed_first_block(
    fixture: &Fixture,
    mutated_block: &[u8],
) -> TestResult<MemorySnapshotStore> {
    let original_manifest = fixture.encoded.manifest_bytes();
    let descriptor_start = descriptor_offset(&fixture.encoded, 0, 0)?;
    let encoded_len_offset = descriptor_start
        .checked_add(OFF_DESCRIPTOR_ENCODED_LEN)
        .ok_or("descriptor encoded length offset overflowed")?;
    let digest_offset = descriptor_start
        .checked_add(OFF_DESCRIPTOR_SHA256)
        .ok_or("descriptor hash offset overflowed")?;
    let old_encoded_len = read_u32(original_manifest, encoded_len_offset)?;
    let old_compressed_len = old_encoded_len
        .checked_sub(CONTENT_HEADER_LEN_U32)
        .ok_or("old descriptor is shorter than content header")?;
    let new_encoded_len = u32::try_from(mutated_block.len())?;
    if mutated_block.len() < CONTENT_HEADER_LEN {
        return Err("mutated content block is shorter than its header".into());
    }
    let new_compressed_len = new_encoded_len
        .checked_sub(CONTENT_HEADER_LEN_U32)
        .ok_or("new descriptor is shorter than content header")?;
    let digest: [u8; 32] = Sha256::digest(mutated_block).into();

    let old_total = read_u64(original_manifest, OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN)?;
    let new_total = old_total
        .checked_sub(u64::from(old_compressed_len))
        .and_then(|value| value.checked_add(u64::from(new_compressed_len)))
        .ok_or("rehashed compressed payload total overflowed")?;
    let mut manifest_bytes = original_manifest.to_vec();
    write_u32(&mut manifest_bytes, encoded_len_offset, new_encoded_len)?;
    write_bytes(&mut manifest_bytes, digest_offset, &digest)?;
    write_u64(
        &mut manifest_bytes,
        OFF_MANIFEST_COMPRESSED_PAYLOAD_LEN,
        new_total,
    )?;
    refresh_manifest_checksum(&mut manifest_bytes)?;

    let original_block = fixture
        .encoded
        .blocks()
        .first()
        .ok_or("fixture has no first content block")?;
    let new_key = format!("{CONTENT_KEY_PREFIX}{}", lower_hex(&digest));
    let mut store = fixture.store.clone();
    store.put(&new_key, mutated_block)?;
    if new_key != original_block.key() {
        store.remove(original_block.key())?;
    }
    store.put(MANIFEST_KEY, &manifest_bytes)?;
    Ok(store)
}

fn altered_manifest(
    encoded: &EncodedSnapshot,
    refresh_checksum: bool,
    mutate: impl FnOnce(&mut Vec<u8>) -> TestResult<()>,
) -> TestResult<Vec<u8>> {
    let mut bytes = encoded.manifest_bytes().to_vec();
    mutate(&mut bytes)?;
    if refresh_checksum {
        refresh_manifest_checksum(&mut bytes)?;
    }
    Ok(bytes)
}

fn refresh_manifest_checksum(bytes: &mut [u8]) -> TestResult<()> {
    let body_len = bytes
        .len()
        .checked_sub(MANIFEST_CHECKSUM_LEN)
        .ok_or("manifest is shorter than checksum")?;
    let digest = Sha256::digest(bytes.get(..body_len).ok_or("manifest body is missing")?);
    write_bytes(bytes, body_len, digest.as_slice())
}

fn descriptor_offset(
    encoded: &EncodedSnapshot,
    ordinal: usize,
    relative: usize,
) -> TestResult<usize> {
    let descriptor_bytes = ordinal
        .checked_mul(CHUNK_DESCRIPTOR_LEN)
        .ok_or("descriptor ordinal overflowed")?;
    let descriptor_start = MANIFEST_FIXED_HEADER_LEN
        .checked_add(encoded.manifest().core_build_id().len())
        .and_then(|value| value.checked_add(descriptor_bytes))
        .ok_or("descriptor start overflowed")?;
    descriptor_start
        .checked_add(relative)
        .ok_or_else(|| "descriptor relative offset overflowed".into())
}

fn write_bytes(bytes: &mut [u8], offset: usize, replacement: &[u8]) -> TestResult<()> {
    let end = offset
        .checked_add(replacement.len())
        .ok_or("write end overflowed")?;
    let target = bytes
        .get_mut(offset..end)
        .ok_or("write range escaped bytes")?;
    target.copy_from_slice(replacement);
    Ok(())
}

fn write_u16(bytes: &mut [u8], offset: usize, value: u16) -> TestResult<()> {
    write_bytes(bytes, offset, &value.to_be_bytes())
}

fn write_u32(bytes: &mut [u8], offset: usize, value: u32) -> TestResult<()> {
    write_bytes(bytes, offset, &value.to_be_bytes())
}

fn write_u64(bytes: &mut [u8], offset: usize, value: u64) -> TestResult<()> {
    write_bytes(bytes, offset, &value.to_be_bytes())
}

fn read_u32(bytes: &[u8], offset: usize) -> TestResult<u32> {
    let end = offset.checked_add(4).ok_or("u32 read end overflowed")?;
    let source = bytes
        .get(offset..end)
        .ok_or("u32 read range escaped bytes")?;
    let array: [u8; 4] = source
        .try_into()
        .map_err(|_| "u32 read did not produce four bytes")?;
    Ok(u32::from_be_bytes(array))
}

fn read_u64(bytes: &[u8], offset: usize) -> TestResult<u64> {
    let end = offset.checked_add(8).ok_or("u64 read end overflowed")?;
    let source = bytes
        .get(offset..end)
        .ok_or("u64 read range escaped bytes")?;
    let array: [u8; 8] = source
        .try_into()
        .map_err(|_| "u64 read did not produce eight bytes")?;
    Ok(u64::from_be_bytes(array))
}

fn flip_bit(bytes: &mut [u8], offset: usize, bit: usize) -> TestResult<()> {
    let shift = u32::try_from(bit)?;
    let mask = 1_u8.checked_shl(shift).ok_or("bit flip shift escaped u8")?;
    let target = bytes
        .get_mut(offset)
        .ok_or("bit flip offset escaped bytes")?;
    *target ^= mask;
    Ok(())
}

fn replace_with_random_byte(
    bytes: &mut [u8],
    offset: usize,
    rng: &mut DeterministicRng,
) -> TestResult<()> {
    let target = bytes
        .get_mut(offset)
        .ok_or("random replacement offset escaped bytes")?;
    *target = target.wrapping_add(rng.next_nonzero_byte());
    Ok(())
}

fn lower_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::new();
    for byte in bytes {
        let high = usize::from(byte >> 4);
        let low = usize::from(byte & 0x0f);
        if let (Some(high_digit), Some(low_digit)) = (HEX.get(high), HEX.get(low)) {
            output.push(char::from(*high_digit));
            output.push(char::from(*low_digit));
        }
    }
    output
}

fn manifest_decode_outcome(bytes: &[u8], limits: SnapshotLimits) -> ObservedOutcome {
    match panic::catch_unwind(AssertUnwindSafe(|| {
        SnapshotManifest::decode_with_limits(bytes, limits)
    })) {
        Ok(Ok(_)) => ObservedOutcome::Accepted,
        Ok(Err(failure)) => ObservedOutcome::Rejected(failure.kind()),
        Err(payload) => ObservedOutcome::Panicked(panic_message(payload)),
    }
}

fn reopen_outcome(store: &mut MemorySnapshotStore) -> ObservedOutcome {
    match panic::catch_unwind(AssertUnwindSafe(|| {
        SnapshotRepository::reopen(store, SnapshotLimits::default())
    })) {
        Ok(Ok(_)) => ObservedOutcome::Accepted,
        Ok(Err(failure)) => ObservedOutcome::Rejected(failure.kind()),
        Err(payload) => ObservedOutcome::Panicked(panic_message(payload)),
    }
}

fn assert_manifest_rejected(
    case: &str,
    bytes: &[u8],
    expected: SnapshotErrorKind,
) -> TestResult<()> {
    assert_rejected_outcome(
        case,
        manifest_decode_outcome(bytes, SnapshotLimits::default()),
        Some(expected),
    )
}

fn assert_manifest_rejected_with_limits(
    case: &str,
    bytes: &[u8],
    limits: SnapshotLimits,
    expected: SnapshotErrorKind,
) -> TestResult<()> {
    assert_rejected_outcome(case, manifest_decode_outcome(bytes, limits), Some(expected))
}

fn assert_manifest_rejected_any(case: &str, bytes: &[u8]) -> TestResult<()> {
    assert_rejected_outcome(
        case,
        manifest_decode_outcome(bytes, SnapshotLimits::default()),
        None,
    )
}

fn assert_reopen_rejected(
    case: &str,
    store: &mut MemorySnapshotStore,
    expected: SnapshotErrorKind,
) -> TestResult<()> {
    assert_rejected_outcome(case, reopen_outcome(store), Some(expected))
}

fn assert_block_mutation_rejected(
    store: &mut MemorySnapshotStore,
    key: &str,
    original: &[u8],
    mutated: &[u8],
    case: &str,
    expected: SnapshotErrorKind,
) -> TestResult<()> {
    store.put(key, mutated)?;
    let outcome = reopen_outcome(store);
    store.put(key, original)?;
    assert_rejected_outcome(case, outcome, Some(expected))
}

fn assert_rejected_outcome(
    case: &str,
    outcome: ObservedOutcome,
    expected: Option<SnapshotErrorKind>,
) -> TestResult<()> {
    match outcome {
        ObservedOutcome::Rejected(actual) => match expected {
            Some(expected_kind) if actual != expected_kind => {
                Err(format!("{case}: expected {expected_kind:?}, got {actual:?}").into())
            }
            _ => Ok(()),
        },
        ObservedOutcome::Accepted => {
            Err(format!("{case}: corrupted input unexpectedly returned Ok").into())
        }
        ObservedOutcome::Panicked(message) => Err(format!(
            "{case}: corrupted input panicked instead of returning Err: {message}"
        )
        .into()),
    }
}

fn panic_message(payload: Box<dyn Any + Send>) -> String {
    if let Some(message) = payload.downcast_ref::<&str>() {
        return (*message).to_owned();
    }
    if let Some(message) = payload.downcast_ref::<String>() {
        return message.clone();
    }
    "non-string panic payload".to_owned()
}
