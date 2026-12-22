//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/tests/corruption_matrix.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   对完整 incident 包执行全位置截断、插入、删除、位翻转和固定 seed 变异矩阵，
//!   并在重算校验和后验证解析结果只能明确拒绝或规范往返。
//!
//! 边界与不变量：
//!   测试只操作内存合成包，不访问正式存档、生产路径或外部服务。
//!
//! 失败语义：
//!   任意损坏输入被半接受、解析与离线校验结论不一致或成功解码不能逐字节重编码都会失败。
//!
//! 最近修改：2026-12-22 18:43:19 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

mod common;

use common::{minimal_package, sample_package, section_span, write_bytes, TestResult};
use sxb_incident::{
    validate_offline, IncidentCodecError, IncidentPackage, SectionId, CHECKSUM_LEN, HEADER_LEN,
    MIN_PACKAGE_LEN,
};

struct SplitMix64(u64);

impl SplitMix64 {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.0;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn index(&mut self, upper: usize) -> TestResult<usize> {
        let bound = u64::try_from(upper)?;
        if bound == 0 {
            return Err("cannot choose from an empty range".into());
        }
        Ok(usize::try_from(self.next() % bound)?)
    }
}

fn read_u32(bytes: &[u8], offset: usize) -> TestResult<u32> {
    let end = offset.checked_add(4).ok_or("u32 offset overflow")?;
    let slice = bytes.get(offset..end).ok_or("u32 read out of bounds")?;
    Ok(u32::from_be_bytes(
        slice.try_into().map_err(|_| "u32 length mismatch")?,
    ))
}

fn find_bytes(haystack: &[u8], needle: &[u8]) -> TestResult<usize> {
    haystack
        .windows(needle.len())
        .position(|window| window == needle)
        .ok_or_else(|| "expected byte sequence missing".into())
}

#[test]
fn every_truncation_insert_delete_and_single_bit_flip_is_rejected() -> TestResult {
    let valid = sample_package()?.encode()?;

    for prefix_len in 0..valid.len() {
        let prefix = valid.get(..prefix_len).ok_or("missing prefix")?;
        assert!(IncidentPackage::decode(prefix).is_err());
        assert!(validate_offline(prefix).is_err());
    }

    for offset in 0..valid.len() {
        for bit in 0_u32..8_u32 {
            let mut mutated = valid.clone();
            let byte = mutated.get_mut(offset).ok_or("missing bit-flip byte")?;
            *byte ^= 1_u8.checked_shl(bit).ok_or("invalid bit shift")?;
            assert!(
                IncidentPackage::decode(&mutated).is_err(),
                "single-bit mutation at offset {offset}, bit {bit} was accepted"
            );
            assert!(validate_offline(&mutated).is_err());
        }
    }

    for offset in 0..=valid.len() {
        let prefix = valid.get(..offset).ok_or("missing insertion prefix")?;
        let suffix = valid.get(offset..).ok_or("missing insertion suffix")?;
        for inserted in [0x00_u8, 0xff_u8] {
            let mut expanded = Vec::with_capacity(valid.len().saturating_add(1));
            expanded.extend_from_slice(prefix);
            expanded.push(inserted);
            expanded.extend_from_slice(suffix);
            assert!(
                IncidentPackage::decode(&expanded).is_err(),
                "insertion at offset {offset} was accepted"
            );
        }
    }

    for offset in 0..valid.len() {
        let prefix = valid.get(..offset).ok_or("missing deletion prefix")?;
        let suffix = valid
            .get(offset.saturating_add(1)..)
            .ok_or("missing deletion suffix")?;
        let mut shortened = Vec::with_capacity(valid.len().saturating_sub(1));
        shortened.extend_from_slice(prefix);
        shortened.extend_from_slice(suffix);
        assert!(
            IncidentPackage::decode(&shortened).is_err(),
            "deletion at offset {offset} was accepted"
        );
    }
    Ok(())
}

#[test]
fn fixed_seed_resigned_mutations_are_rejected_or_canonically_reencoded() -> TestResult {
    let valid = sample_package()?.encode()?;
    let body_len = valid
        .len()
        .checked_sub(CHECKSUM_LEN)
        .ok_or("package shorter than checksum")?;
    let mut random = SplitMix64(0x9d7d_9df5_83c2_a21b);

    for _ in 0..2_048 {
        let mut mutated = valid.clone();
        let mutation_count = random.index(4)?.saturating_add(1);
        for _ in 0..mutation_count {
            let offset = random.index(body_len)?;
            let bit = u32::try_from(random.index(8)?)?;
            let byte = mutated.get_mut(offset).ok_or("missing resigned byte")?;
            *byte ^= 1_u8.checked_shl(bit).ok_or("invalid resigned bit shift")?;
        }
        common::refresh_checksum(&mut mutated)?;

        match IncidentPackage::decode(&mutated) {
            Ok(package) => {
                assert_eq!(package.encode()?, mutated);
                let report = validate_offline(&mutated)?;
                assert_eq!(report.package_bytes(), u64::try_from(mutated.len())?);
            }
            Err(_) => {
                assert!(validate_offline(&mutated).is_err());
            }
        }
    }
    Ok(())
}

#[test]
fn declared_package_section_and_field_lengths_fail_closed() -> TestResult {
    let valid = sample_package()?.encode()?;

    for invalid_count in [0_u16, 2_u16, 6_u16] {
        let mut mutated = valid.clone();
        write_bytes(&mut mutated, 22, &invalid_count.to_be_bytes())?;
        common::refresh_checksum(&mut mutated)?;
        assert_eq!(
            IncidentPackage::decode(&mutated),
            Err(IncidentCodecError::InvalidSectionCount(invalid_count))
        );
    }

    let mut zero_total = valid.clone();
    write_bytes(&mut zero_total, 14, &0_u64.to_be_bytes())?;
    common::refresh_checksum(&mut zero_total)?;
    assert_eq!(
        IncidentPackage::decode(&zero_total),
        Err(IncidentCodecError::InvalidTotalLength {
            declared: 0,
            actual: zero_total.len(),
        })
    );

    let environment = section_span(&valid, SectionId::Environment)?;
    let mut oversized_section = valid.clone();
    let oversized_length = u32::try_from(
        environment
            .body_len
            .checked_add(1)
            .ok_or("section length overflow")?,
    )?;
    write_bytes(
        &mut oversized_section,
        environment.header_offset + 4,
        &oversized_length.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut oversized_section)?;
    assert!(matches!(
        IncidentPackage::decode(&oversized_section),
        Err(IncidentCodecError::UnexpectedTrailingBytes {
            field: "environment",
            ..
        })
    ));

    let failure = section_span(&valid, SectionId::Failure)?;
    let mut shortened_last_section = valid.clone();
    let shortened_length = u32::try_from(
        failure
            .body_len
            .checked_sub(1)
            .ok_or("failure length underflow")?,
    )?;
    write_bytes(
        &mut shortened_last_section,
        failure.header_offset + 4,
        &shortened_length.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut shortened_last_section)?;
    assert!(matches!(
        IncidentPackage::decode(&shortened_last_section),
        Err(IncidentCodecError::InvalidFieldLength {
            field: "failure.summary",
            ..
        })
    ));

    let mut nested_length = valid.clone();
    let declared_text = u32::try_from(sxb_incident::MAX_TEXT_BYTES)?;
    write_bytes(
        &mut nested_length,
        environment.body_offset,
        &declared_text.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut nested_length)?;
    assert!(matches!(
        IncidentPackage::decode(&nested_length),
        Err(IncidentCodecError::InvalidFieldLength {
            field: "environment.game.version",
            length,
            ..
        }) if length == sxb_incident::MAX_TEXT_BYTES
    ));

    let mut recomputed_trailing = common::without_checksum(&valid)?;
    recomputed_trailing.push(0);
    let recomputed_trailing = common::finish_package(recomputed_trailing)?;
    assert!(matches!(
        IncidentPackage::decode(&recomputed_trailing),
        Err(IncidentCodecError::UnexpectedTrailingBytes {
            field: "package",
            remaining: 1,
        })
    ));
    Ok(())
}

#[test]
fn noncanonical_boolean_optional_ring_and_failure_fields_fail_closed() -> TestResult {
    let valid = sample_package()?.encode()?;

    let config = section_span(&valid, SectionId::Config)?;
    let mut bad_boolean = valid.clone();
    let config_body = bad_boolean
        .get(config.body_offset..config.end)
        .ok_or("config body missing")?;
    let scope_len = usize::try_from(read_u32(config_body, 4)?)?;
    let boolean_offset = config
        .body_offset
        .checked_add(8)
        .and_then(|offset| offset.checked_add(scope_len))
        .ok_or("config boolean offset overflow")?;
    *bad_boolean
        .get_mut(boolean_offset)
        .ok_or("config boolean byte missing")? = 2;
    common::refresh_checksum(&mut bad_boolean)?;
    assert_eq!(
        IncidentPackage::decode(&bad_boolean),
        Err(IncidentCodecError::InvalidBoolean {
            field: "config.developer_mode",
            value: 2,
        })
    );

    let ui = section_span(&valid, SectionId::Ui)?;
    let mut bad_optional = valid.clone();
    let ui_body = bad_optional
        .get(ui.body_offset..ui.end)
        .ok_or("ui body missing")?;
    let surface_len = usize::try_from(read_u32(ui_body, 0)?)?;
    let view_field = 4_usize
        .checked_add(surface_len)
        .ok_or("ui view field overflow")?;
    let view_len = usize::try_from(read_u32(ui_body, view_field)?)?;
    let focused_marker = view_field
        .checked_add(4)
        .and_then(|offset| offset.checked_add(view_len))
        .ok_or("ui focused marker overflow")?;
    let focused_marker_offset = ui
        .body_offset
        .checked_add(focused_marker)
        .ok_or("ui body offset overflow")?;
    *bad_optional
        .get_mut(focused_marker_offset)
        .ok_or("ui focused marker byte missing")? = 2;
    common::refresh_checksum(&mut bad_optional)?;
    assert_eq!(
        IncidentPackage::decode(&bad_optional),
        Err(IncidentCodecError::InvalidBoolean {
            field: "ui.focused_control",
            value: 2,
        })
    );

    let history = section_span(&valid, SectionId::RecentActions)?;
    let mut zero_capacity = valid.clone();
    write_bytes(
        &mut zero_capacity,
        history.body_offset,
        &0_u32.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut zero_capacity)?;
    assert_eq!(
        IncidentPackage::decode(&zero_capacity),
        Err(IncidentCodecError::RingCapacityInvalid { capacity: 0 })
    );

    let failure = section_span(&valid, SectionId::Failure)?;
    let failure_body = valid
        .get(failure.body_offset..failure.end)
        .ok_or("failure body missing")?;
    let first_seen = 1_700_000_000_000_u64.to_be_bytes();
    let last_seen = 1_700_000_001_000_u64.to_be_bytes();
    let first_offset = find_bytes(failure_body, &first_seen)?;
    let last_offset = find_bytes(failure_body, &last_seen)?;

    let mut invalid_time = valid.clone();
    let invalid_first = 1_700_000_001_001_u64.to_be_bytes();
    write_bytes(
        &mut invalid_time,
        failure.body_offset + first_offset,
        &invalid_first,
    )?;
    common::refresh_checksum(&mut invalid_time)?;
    assert_eq!(
        IncidentPackage::decode(&invalid_time),
        Err(IncidentCodecError::InvalidTimeRange {
            first: 1_700_000_001_001,
            last: 1_700_000_001_000,
        })
    );

    let mut zero_occurrence = valid;
    let count_offset = last_offset.checked_add(8).ok_or("count offset overflow")?;
    write_bytes(
        &mut zero_occurrence,
        failure.body_offset + count_offset,
        &0_u64.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut zero_occurrence)?;
    assert_eq!(
        IncidentPackage::decode(&zero_occurrence),
        Err(IncidentCodecError::ZeroOccurrenceCount)
    );

    let minimal = minimal_package()?.encode()?;
    assert!(minimal.len() >= MIN_PACKAGE_LEN);
    assert_eq!(HEADER_LEN + CHECKSUM_LEN, MIN_PACKAGE_LEN);
    Ok(())
}
