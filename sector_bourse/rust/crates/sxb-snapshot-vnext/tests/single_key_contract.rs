//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/tests/single_key_contract.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   通过公开 API 验证默认单 key 二进制/文本快照往返、确定性、严格失败语义和物理资源边界。
//!
//! 边界与不变量：
//!   测试不访问文件系统或游戏 PersistentData，只覆盖 crate 自身稳定 wire contract。
//!
//! 失败与恢复：
//!   损坏、截断、尾随字节、版本错配、非规范编码及长度溢出必须 fail closed。
//!
//! 已知风险：
//!   本测试不证明游戏 JVM/宿主字符串长度限制；该实测仍归 WP0/WP8。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::error::Error;
use std::io::{self, Read, Write};
use sxb_snapshot_vnext::{
    decode_single_key_snapshot, decode_single_key_snapshot_text,
    decode_single_key_snapshot_text_with_limits, decode_single_key_snapshot_to,
    decode_single_key_snapshot_to_with_limits, decode_single_key_snapshot_with_limits,
    encode_single_key_snapshot, encode_single_key_snapshot_from_reader,
    encode_single_key_snapshot_from_reader_with_limits, encode_single_key_snapshot_string,
    encode_single_key_snapshot_string_with_limits, encode_single_key_snapshot_with_limits,
    SingleKeySnapshotLimits, SnapshotError, SnapshotErrorKind, SINGLE_KEY_SCHEMA_VERSION,
    SINGLE_KEY_SNAPSHOT_KEY, SINGLE_KEY_TEXT_PREFIX, SINGLE_KEY_ZSTD_COMPRESSION_LEVEL,
    SINGLE_KEY_ZSTD_WINDOW_LOG,
};

const FIXED_HEADER_LEN: usize = 102;
const CHECKSUM_LEN: usize = 32;
const OFF_MAGIC: usize = 0;
const OFF_SCHEMA_VERSION: usize = 8;
const OFF_FLAGS: usize = 12;
const OFF_STATE_LEN: usize = 16;
const OFF_COMPRESSED_LEN: usize = 24;
const OFF_STATE_SHA256: usize = 32;
const OFF_COMPRESSED_SHA256: usize = 64;
const OFF_CORE_BUILD_ID_LEN: usize = 96;
const OFF_CODEC_ID: usize = 98;
const OFF_COMPRESSION_LEVEL: usize = 99;
const OFF_WINDOW_LOG: usize = 100;
const OFF_FRAME_COUNT: usize = 101;
const OVER_4M_LEN: usize = 4_300_000;

#[test]
fn empty_small_and_default_key_contract_are_closed() -> Result<(), Box<dyn Error>> {
    assert_eq!(SINGLE_KEY_SNAPSHOT_KEY, "sector_bourse.save");
    assert_eq!(SINGLE_KEY_SCHEMA_VERSION, 1);
    assert_eq!(SINGLE_KEY_TEXT_PREFIX, "SXB1:");
    assert_eq!(SINGLE_KEY_ZSTD_COMPRESSION_LEVEL, 3);
    assert_eq!(SINGLE_KEY_ZSTD_WINDOW_LOG, 23);

    let empty = encode_single_key_snapshot("core-empty", &[])?;
    assert_eq!(empty.metadata().schema_version(), SINGLE_KEY_SCHEMA_VERSION);
    assert_eq!(empty.metadata().core_build_id(), "core-empty");
    assert_eq!(empty.metadata().state_len(), 0);
    assert_eq!(
        empty.metadata().state_sha256(),
        <[u8; 32]>::from(Sha256::digest([]))
    );
    assert_eq!(
        empty.metadata().envelope_len(),
        u64::try_from(empty.envelope().len())?
    );
    let decoded_empty = decode_single_key_snapshot(empty.envelope())?;
    assert!(decoded_empty.state().is_empty());
    assert_eq!(decoded_empty.metadata(), empty.metadata());

    let state = b"small opaque core snapshot";
    let encoded = encode_single_key_snapshot("core-small", state)?;
    assert_eq!(encoded.metadata().state_len(), u64::try_from(state.len())?);
    assert_eq!(
        encoded.metadata().state_sha256(),
        <[u8; 32]>::from(Sha256::digest(state))
    );
    assert_eq!(
        encoded.metadata().compressed_sha256(),
        <[u8; 32]>::from(Sha256::digest(
            &encoded.envelope()
                [FIXED_HEADER_LEN + "core-small".len()..encoded.envelope().len() - CHECKSUM_LEN]
        ))
    );
    let decoded = decode_single_key_snapshot(encoded.envelope())?;
    assert_eq!(decoded.state(), state);
    assert_eq!(decoded.metadata(), encoded.metadata());
    Ok(())
}

#[test]
fn repeated_and_streamed_encoding_is_deterministic() -> Result<(), Box<dyn Error>> {
    let state: Vec<u8> = (0..32_769)
        .map(|index| b'a'.wrapping_add(u8::try_from(index % 23).unwrap_or(0)))
        .collect();
    let first = encode_single_key_snapshot("core-deterministic", &state)?;
    let second = encode_single_key_snapshot("core-deterministic", &state)?;
    let streamed =
        encode_single_key_snapshot_from_reader("core-deterministic", ShortReader::new(&state, 7))?;
    let one_byte_reads =
        encode_single_key_snapshot_from_reader("core-deterministic", ShortReader::new(&state, 1))?;

    assert_eq!(first, second);
    assert_eq!(first.envelope(), streamed.envelope());
    assert_eq!(first.metadata(), streamed.metadata());
    assert_eq!(first.envelope(), one_byte_reads.envelope());
    let first_text = first.to_storage_string()?;
    let second_text = encode_single_key_snapshot_string("core-deterministic", &state)?;
    assert_eq!(first_text, second_text);
    assert!(first_text.starts_with(SINGLE_KEY_TEXT_PREFIX));
    assert!(!first_text.contains(['\r', '\n']));
    let decoded = decode_single_key_snapshot_text(&first_text)?;
    assert_eq!(decoded.state(), state.as_slice());
    assert_eq!(decoded.metadata(), first.metadata());
    Ok(())
}

#[test]
fn state_over_four_megabytes_is_never_truncated_by_default() -> Result<(), Box<dyn Error>> {
    let state: Vec<u8> = (0..OVER_4M_LEN)
        .map(|index| u8::try_from(index % 251).unwrap_or(0))
        .collect();
    let encoded =
        encode_single_key_snapshot_from_reader("core-large", ShortReader::new(&state, 4093))?;
    assert_eq!(encoded.metadata().state_len(), u64::try_from(OVER_4M_LEN)?);

    let decoded = decode_single_key_snapshot(encoded.envelope())?;
    assert_eq!(decoded.state().len(), OVER_4M_LEN);
    assert_eq!(decoded.state(), state.as_slice());

    let mut streamed_output = Vec::new();
    let metadata = decode_single_key_snapshot_to(encoded.envelope(), &mut streamed_output)?;
    assert_eq!(metadata, *encoded.metadata());
    assert_eq!(streamed_output, state);
    Ok(())
}

#[test]
fn binary_and_text_round_trip_preserve_metadata() -> Result<(), Box<dyn Error>> {
    let state = vec![0x5a; 257];
    let limits = SingleKeySnapshotLimits::default()
        .with_max_state_bytes(1_000)
        .with_max_compressed_bytes(1_000)
        .with_max_envelope_bytes(2_000);
    let encoded = encode_single_key_snapshot_with_limits("build-text", &state, limits)?;
    let text = encoded.to_storage_string()?;
    let from_helper = encode_single_key_snapshot_string_with_limits("build-text", &state, limits)?;
    assert_eq!(text, from_helper);

    let decoded_binary = decode_single_key_snapshot_with_limits(encoded.envelope(), limits)?;
    let decoded_text = decode_single_key_snapshot_text_with_limits(&text, limits)?;
    assert_eq!(decoded_text.state(), state.as_slice());
    assert_eq!(decoded_binary, decoded_text);
    assert_eq!(decoded_binary.metadata(), encoded.metadata());
    Ok(())
}

#[test]
fn rejects_unknown_version_bad_magic_flags_hashes_and_trailing_bytes() -> Result<(), Box<dyn Error>>
{
    let state = b"validation state";
    let encoded = encode_single_key_snapshot("core-errors", state)?;
    let valid = encoded.envelope();

    let mut bad_magic = valid.to_vec();
    overwrite(&mut bad_magic, OFF_MAGIC, b"BADMAGIC")?;
    assert_error_kind(
        decode_single_key_snapshot(&bad_magic),
        SnapshotErrorKind::InvalidSingleKeySnapshot,
    );

    let mut unknown_version = valid.to_vec();
    overwrite(
        &mut unknown_version,
        OFF_SCHEMA_VERSION,
        &2_u32.to_be_bytes(),
    )?;
    assert_error_kind(
        decode_single_key_snapshot(&unknown_version),
        SnapshotErrorKind::UnsupportedVersion,
    );

    let mut flagged = valid.to_vec();
    overwrite(&mut flagged, OFF_FLAGS, &1_u32.to_be_bytes())?;
    refresh_outer_checksum(&mut flagged)?;
    assert_error_kind(
        decode_single_key_snapshot(&flagged),
        SnapshotErrorKind::NonCanonicalEncoding,
    );

    let mut outer_bad = valid.to_vec();
    let compressed_start = FIXED_HEADER_LEN
        .checked_add("core-errors".len())
        .ok_or("offset overflow")?;
    let first_compressed = outer_bad
        .get_mut(compressed_start)
        .ok_or("compressed byte missing")?;
    *first_compressed ^= 0x5a;
    assert_error_kind(
        decode_single_key_snapshot(&outer_bad),
        SnapshotErrorKind::EnvelopeHashMismatch,
    );

    let mut compressed_hash_bad = valid.to_vec();
    let compressed_hash_byte = compressed_hash_bad
        .get_mut(OFF_COMPRESSED_SHA256)
        .ok_or("compressed hash byte missing")?;
    *compressed_hash_byte ^= 0xff;
    refresh_outer_checksum(&mut compressed_hash_bad)?;
    assert_error_kind(
        decode_single_key_snapshot(&compressed_hash_bad),
        SnapshotErrorKind::CompressedHashMismatch,
    );

    let mut state_hash_bad = valid.to_vec();
    let state_hash_byte = state_hash_bad
        .get_mut(OFF_STATE_SHA256)
        .ok_or("state hash byte missing")?;
    *state_hash_byte ^= 0xff;
    refresh_outer_checksum(&mut state_hash_bad)?;
    assert_error_kind(
        decode_single_key_snapshot(&state_hash_bad),
        SnapshotErrorKind::StateHashMismatch,
    );

    let mut trailing = valid.to_vec();
    trailing.push(0);
    assert_error_kind(
        decode_single_key_snapshot(&trailing),
        SnapshotErrorKind::TrailingBytes,
    );
    Ok(())
}

#[test]
fn rejects_truncation_at_every_boundary() -> Result<(), Box<dyn Error>> {
    let encoded = encode_single_key_snapshot("core-truncate", b"truncate me")?;
    let valid = encoded.envelope();
    let cut_points = [
        0_usize,
        1,
        7,
        8,
        101,
        102,
        FIXED_HEADER_LEN.saturating_add("core-truncate".len()),
        valid.len().saturating_sub(CHECKSUM_LEN + 1),
        valid.len().saturating_sub(CHECKSUM_LEN),
        valid.len().saturating_sub(1),
    ];
    for cut in cut_points {
        let truncated = valid.get(..cut).ok_or("cut exceeds envelope")?;
        assert_error_kind(
            decode_single_key_snapshot(truncated),
            SnapshotErrorKind::Truncated,
        );
    }
    Ok(())
}

#[test]
fn rejects_noncanonical_zstd_frames_and_compression_parameters() -> Result<(), Box<dyn Error>> {
    let state = vec![b'q'; 4_096];
    let encoded = encode_single_key_snapshot("core-frame", &state)?;
    let prefix_len = FIXED_HEADER_LEN
        .checked_add("core-frame".len())
        .ok_or("prefix overflow")?;
    let compressed = encoded
        .envelope()
        .get(prefix_len..encoded.envelope().len().saturating_sub(CHECKSUM_LEN))
        .ok_or("compressed slice missing")?;

    let mut doubled = Vec::new();
    doubled.extend_from_slice(compressed);
    doubled.extend_from_slice(compressed);
    let multi_frame = rebuild_envelope(
        "core-frame",
        u64::try_from(state.len())?,
        &state,
        &doubled,
        1,
        3,
        SINGLE_KEY_ZSTD_WINDOW_LOG,
        1,
    );
    assert_error_kind(
        decode_single_key_snapshot(&multi_frame),
        SnapshotErrorKind::NonCanonicalEncoding,
    );

    let bulk = zstd::bulk::compress(&state, 3)?;
    let non_streaming = rebuild_envelope(
        "core-frame",
        u64::try_from(state.len())?,
        &state,
        &bulk,
        1,
        3,
        SINGLE_KEY_ZSTD_WINDOW_LOG,
        1,
    );
    assert_error_kind(
        decode_single_key_snapshot(&non_streaming),
        SnapshotErrorKind::NonCanonicalEncoding,
    );

    let mut future_codec = encoded.envelope().to_vec();
    overwrite(&mut future_codec, OFF_CODEC_ID, &[2])?;
    refresh_outer_checksum(&mut future_codec)?;
    assert_error_kind(
        decode_single_key_snapshot(&future_codec),
        SnapshotErrorKind::UnsupportedCompression,
    );

    let mut future_level = encoded.envelope().to_vec();
    overwrite(&mut future_level, OFF_COMPRESSION_LEVEL, &[4])?;
    refresh_outer_checksum(&mut future_level)?;
    assert_error_kind(
        decode_single_key_snapshot(&future_level),
        SnapshotErrorKind::UnsupportedCompression,
    );

    let mut future_window = encoded.envelope().to_vec();
    overwrite(&mut future_window, OFF_WINDOW_LOG, &[24])?;
    refresh_outer_checksum(&mut future_window)?;
    assert_error_kind(
        decode_single_key_snapshot(&future_window),
        SnapshotErrorKind::UnsupportedCompression,
    );

    let mut two_frames = encoded.envelope().to_vec();
    overwrite(&mut two_frames, OFF_FRAME_COUNT, &[2])?;
    refresh_outer_checksum(&mut two_frames)?;
    assert_error_kind(
        decode_single_key_snapshot(&two_frames),
        SnapshotErrorKind::NonCanonicalEncoding,
    );
    Ok(())
}

#[test]
fn rejects_length_overflow_corrupt_zstd_and_invalid_core_build_id() -> Result<(), Box<dyn Error>> {
    let encoded = encode_single_key_snapshot("core-overflow", b"overflow")?;

    let mut overflow = encoded.envelope().to_vec();
    overwrite(&mut overflow, OFF_COMPRESSED_LEN, &u64::MAX.to_be_bytes())?;
    refresh_outer_checksum(&mut overflow)?;
    assert_error_kind(
        decode_single_key_snapshot(&overflow),
        SnapshotErrorKind::LimitExceeded,
    );

    let mut huge_state = encoded.envelope().to_vec();
    overwrite(&mut huge_state, OFF_STATE_LEN, &u64::MAX.to_be_bytes())?;
    refresh_outer_checksum(&mut huge_state)?;
    assert_error_kind(
        decode_single_key_snapshot(&huge_state),
        SnapshotErrorKind::PayloadLengthMismatch,
    );

    let mut invalid_build = encoded.envelope().to_vec();
    overwrite(&mut invalid_build, FIXED_HEADER_LEN, b"bad build id")?;
    refresh_outer_checksum(&mut invalid_build)?;
    assert_error_kind(
        decode_single_key_snapshot(&invalid_build),
        SnapshotErrorKind::InvalidCoreBuildId,
    );

    let prefix_len = FIXED_HEADER_LEN
        .checked_add(encoded.metadata().core_build_id().len())
        .ok_or("prefix overflow")?;
    let checksum_start = encoded.envelope().len().saturating_sub(CHECKSUM_LEN);
    let compressed = encoded
        .envelope()
        .get(prefix_len..checksum_start)
        .ok_or("compressed payload missing")?
        .to_vec();
    let mut corrupt_compressed = compressed;
    let middle = corrupt_compressed
        .len()
        .checked_div(2)
        .ok_or("middle overflow")?;
    let byte = corrupt_compressed.get_mut(middle).ok_or("middle missing")?;
    *byte ^= 0xff;
    let corrupted = rebuild_envelope(
        "core-overflow",
        8,
        b"overflow",
        &corrupt_compressed,
        1,
        3,
        SINGLE_KEY_ZSTD_WINDOW_LOG,
        1,
    );
    let error = decode_single_key_snapshot(&corrupted)
        .err()
        .ok_or("corrupt zstd unexpectedly decoded")?;
    assert!(matches!(
        error.kind(),
        SnapshotErrorKind::DecompressionFailed | SnapshotErrorKind::NonCanonicalEncoding
    ));
    Ok(())
}

#[test]
fn stable_text_rejects_bad_prefix_chars_padding_and_trailing_whitespace(
) -> Result<(), Box<dyn Error>> {
    let encoded = encode_single_key_snapshot("core-text-errors", b"text state")?;
    let text = encoded.to_storage_string()?;

    assert_error_kind(
        decode_single_key_snapshot_text("BAD1:AAAA"),
        SnapshotErrorKind::InvalidSnapshotText,
    );

    let mut bad_char = text.clone();
    let replace_at = SINGLE_KEY_TEXT_PREFIX.len().saturating_add(4);
    let replacement = bad_char
        .get_mut(replace_at..)
        .and_then(|slice| slice.chars().next())
        .ok_or("text replacement missing")?;
    let replacement_len = replacement.len_utf8();
    bad_char.replace_range(replace_at..replace_at + replacement_len, "*");
    assert_error_kind(
        decode_single_key_snapshot_text(&bad_char),
        SnapshotErrorKind::InvalidSnapshotText,
    );

    let mut whitespace = text.clone();
    whitespace.push('\n');
    assert_error_kind(
        decode_single_key_snapshot_text(&whitespace),
        SnapshotErrorKind::InvalidSnapshotText,
    );

    for suffix in 0..24_u32 {
        let build = format!("pad-{suffix}");
        let candidate = encode_single_key_snapshot(&build, b"padding")?.to_storage_string()?;
        let Some(padding_at) = candidate.find('=') else {
            continue;
        };
        let data_index = padding_at.checked_sub(1).ok_or("padding index underflow")?;
        let mut bad_padding = candidate.into_bytes();
        let target = bad_padding
            .get_mut(data_index)
            .ok_or("padding target missing")?;
        *target = b'/';
        let bad_padding = String::from_utf8(bad_padding)?;
        assert_error_kind(
            decode_single_key_snapshot_text(&bad_padding),
            SnapshotErrorKind::InvalidSnapshotText,
        );
        return Ok(());
    }
    Err("did not find a padded encoding to exercise non-canonical padding".into())
}

#[test]
fn physical_limits_are_configurable_and_default_to_no_total_state_cap() -> Result<(), Box<dyn Error>>
{
    let defaults = SingleKeySnapshotLimits::default();
    assert_eq!(defaults.max_state_bytes(), None);
    assert_eq!(defaults.max_compressed_bytes(), None);
    assert_eq!(defaults.max_envelope_bytes(), None);
    assert_eq!(defaults.max_core_build_id_bytes(), 128);
    assert_eq!(defaults.max_zstd_window_log(), 27);

    let state = vec![b'l'; 129];
    assert_error_kind(
        encode_single_key_snapshot_with_limits(
            "build-limit",
            &state,
            defaults.with_max_state_bytes(128),
        ),
        SnapshotErrorKind::LimitExceeded,
    );
    assert_error_kind(
        encode_single_key_snapshot_with_limits(
            "build-limit",
            &state,
            defaults.with_max_compressed_bytes(1),
        ),
        SnapshotErrorKind::LimitExceeded,
    );
    assert_error_kind(
        encode_single_key_snapshot_with_limits(
            "build-limit",
            &state,
            defaults.with_max_envelope_bytes(64),
        ),
        SnapshotErrorKind::LimitExceeded,
    );

    let encoded = encode_single_key_snapshot("build-limit", &state)?;
    assert_error_kind(
        decode_single_key_snapshot_with_limits(
            encoded.envelope(),
            defaults.with_max_state_bytes(128),
        ),
        SnapshotErrorKind::LimitExceeded,
    );
    assert_error_kind(
        decode_single_key_snapshot_with_limits(
            encoded.envelope(),
            defaults.with_max_compressed_bytes(1),
        ),
        SnapshotErrorKind::LimitExceeded,
    );
    assert_error_kind(
        decode_single_key_snapshot_with_limits(
            encoded.envelope(),
            defaults.with_max_envelope_bytes(64),
        ),
        SnapshotErrorKind::LimitExceeded,
    );
    assert_error_kind(
        decode_single_key_snapshot_with_limits(
            encoded.envelope(),
            defaults.with_max_zstd_window_log(22),
        ),
        SnapshotErrorKind::InvalidLimits,
    );
    assert_error_kind(
        encode_single_key_snapshot_with_limits(
            "build-limit",
            &state,
            defaults.with_max_state_bytes(0),
        ),
        SnapshotErrorKind::InvalidLimits,
    );
    Ok(())
}

#[test]
fn reader_and_writer_failures_have_stable_categories() -> Result<(), Box<dyn Error>> {
    assert_error_kind(
        encode_single_key_snapshot_from_reader(
            "build-reader-fail",
            FailingReader { remaining: 128 },
        ),
        SnapshotErrorKind::SourceReadFailed,
    );

    let encoded = encode_single_key_snapshot("build-writer-fail", &vec![b'w'; 70_000])?;
    assert_error_kind(
        decode_single_key_snapshot_to(encoded.envelope(), &mut FailingWriter),
        SnapshotErrorKind::TargetWriteFailed,
    );
    assert_error_kind(
        decode_single_key_snapshot_to_with_limits(
            encoded.envelope(),
            SingleKeySnapshotLimits::default().with_max_envelope_bytes(10),
            &mut Vec::new(),
        ),
        SnapshotErrorKind::LimitExceeded,
    );
    Ok(())
}

#[test]
fn core_build_id_validation_rejects_empty_space_and_excess_length() -> Result<(), Box<dyn Error>> {
    assert_error_kind(
        encode_single_key_snapshot("", b"state"),
        SnapshotErrorKind::InvalidCoreBuildId,
    );
    assert_error_kind(
        encode_single_key_snapshot("bad build", b"state"),
        SnapshotErrorKind::InvalidCoreBuildId,
    );
    assert_error_kind(
        encode_single_key_snapshot_from_reader_with_limits(
            "long-build-id",
            &b"state"[..],
            SingleKeySnapshotLimits::default().with_max_core_build_id_bytes(4),
        ),
        SnapshotErrorKind::LimitExceeded,
    );
    Ok(())
}

fn assert_error_kind<T: std::fmt::Debug>(
    result: Result<T, SnapshotError>,
    expected: SnapshotErrorKind,
) {
    let failure = result.err();
    assert_eq!(
        failure.as_ref().map(SnapshotError::kind),
        Some(expected),
        "{failure:?}"
    );
}

fn overwrite(bytes: &mut [u8], offset: usize, replacement: &[u8]) -> Result<(), Box<dyn Error>> {
    let end = offset
        .checked_add(replacement.len())
        .ok_or("range overflow")?;
    let target = bytes
        .get_mut(offset..end)
        .ok_or("replacement range missing")?;
    target.copy_from_slice(replacement);
    Ok(())
}

fn refresh_outer_checksum(bytes: &mut [u8]) -> Result<(), Box<dyn Error>> {
    let checksum_offset = bytes
        .len()
        .checked_sub(CHECKSUM_LEN)
        .ok_or("short envelope")?;
    let checksum = Sha256::digest(bytes.get(..checksum_offset).ok_or("body missing")?);
    let target = bytes.get_mut(checksum_offset..).ok_or("checksum missing")?;
    target.copy_from_slice(checksum.as_slice());
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn rebuild_envelope(
    core_build_id: &str,
    state_len: u64,
    state: &[u8],
    compressed: &[u8],
    codec_id: u8,
    level: u8,
    window_log: u8,
    frame_count: u8,
) -> Vec<u8> {
    let mut envelope = vec![0_u8; FIXED_HEADER_LEN];
    envelope[OFF_MAGIC..8].copy_from_slice(b"SXB-ONLY");
    envelope[OFF_SCHEMA_VERSION..12].copy_from_slice(&SINGLE_KEY_SCHEMA_VERSION.to_be_bytes());
    envelope[OFF_FLAGS..16].copy_from_slice(&0_u32.to_be_bytes());
    envelope[OFF_STATE_LEN..24].copy_from_slice(&state_len.to_be_bytes());
    envelope[OFF_COMPRESSED_LEN..32].copy_from_slice(
        &u64::try_from(compressed.len())
            .unwrap_or(u64::MAX)
            .to_be_bytes(),
    );
    envelope[OFF_STATE_SHA256..64].copy_from_slice(&Sha256::digest(state));
    envelope[OFF_COMPRESSED_SHA256..96].copy_from_slice(&Sha256::digest(compressed));
    envelope[OFF_CORE_BUILD_ID_LEN..98].copy_from_slice(
        &u16::try_from(core_build_id.len())
            .unwrap_or(u16::MAX)
            .to_be_bytes(),
    );
    envelope[OFF_CODEC_ID] = codec_id;
    envelope[OFF_COMPRESSION_LEVEL] = level;
    envelope[OFF_WINDOW_LOG] = window_log;
    envelope[OFF_FRAME_COUNT] = frame_count;
    envelope.extend_from_slice(core_build_id.as_bytes());
    envelope.extend_from_slice(compressed);
    let checksum = Sha256::digest(&envelope);
    envelope.extend_from_slice(&checksum);
    envelope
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
            .ok_or_else(|| io::Error::other("short reader buffer missing"))?;
        target.copy_from_slice(source);
        self.offset = self.offset.saturating_add(take);
        Ok(take)
    }
}

struct FailingReader {
    remaining: usize,
}

impl Read for FailingReader {
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        if self.remaining == 0 {
            return Err(io::Error::other("injected source read failure"));
        }
        let take = self.remaining.min(buffer.len());
        let target = buffer
            .get_mut(..take)
            .ok_or_else(|| io::Error::other("failing reader buffer missing"))?;
        target.fill(b'r');
        self.remaining = self.remaining.saturating_sub(take);
        Ok(take)
    }
}

struct FailingWriter;

impl Write for FailingWriter {
    fn write(&mut self, _buffer: &[u8]) -> io::Result<usize> {
        Err(io::Error::other("injected target write failure"))
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
