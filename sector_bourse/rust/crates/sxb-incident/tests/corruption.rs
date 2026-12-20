//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/tests/corruption.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   通过重新计算校验和的定向损坏包，证明各损坏类别由对应结构检查而非哈希偶然拒绝。
//!
//! 边界与不变量：
//!   测试只修改内存字节，不读取正式存档或生产证据。
//!
//! 失败语义：
//!   每个负例必须返回精确错误变体；返回成功或错误类别漂移都使测试失败。
//!
//! 最近修改：2026-12-20 07:33:53 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

mod common;

use common::{
    duplicate_section, remove_section, sample_package, section_span, section_spans,
    without_checksum, write_bytes, TestResult,
};
use sxb_incident::{IncidentCodecError, IncidentPackage, SectionId, MAX_TEXT_BYTES};

#[test]
fn bad_checksum_is_rejected() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let mut corrupted = encoded.clone();
    let env = section_span(&corrupted, SectionId::Environment)?;
    let target = corrupted
        .get_mut(env.body_offset)
        .ok_or("environment body missing")?;
    *target ^= 0x40;
    assert_eq!(
        IncidentPackage::decode(&corrupted),
        Err(IncidentCodecError::ChecksumMismatch)
    );
    Ok(())
}

#[test]
fn truncated_and_trailing_bytes_are_rejected() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let truncated_len = encoded.len() - 1;
    let truncated = encoded
        .get(..truncated_len)
        .ok_or("truncated slice missing")?;
    assert!(matches!(
        IncidentPackage::decode(truncated),
        Err(IncidentCodecError::Truncated { .. })
    ));

    let mut trailing = encoded.clone();
    trailing.push(0);
    assert_eq!(
        IncidentPackage::decode(&trailing),
        Err(IncidentCodecError::TrailingBytes {
            declared: u64::try_from(encoded.len())?,
            actual: trailing.len(),
        })
    );
    Ok(())
}

#[test]
fn invalid_total_length_is_rejected_before_allocation() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let mut invalid = encoded.clone();
    write_bytes(&mut invalid, 14, &u64::MAX.to_be_bytes())?;
    common::refresh_checksum(&mut invalid)?;
    assert_eq!(
        IncidentPackage::decode(&invalid),
        Err(IncidentCodecError::InvalidTotalLength {
            declared: u64::MAX,
            actual: invalid.len(),
        })
    );
    Ok(())
}

#[test]
fn duplicate_section_is_rejected_even_with_valid_checksum() -> TestResult {
    let encoded = common::minimal_package()?.encode()?;
    let duplicated = duplicate_section(&encoded, SectionId::Environment)?;
    assert_eq!(
        IncidentPackage::decode(&duplicated),
        Err(IncidentCodecError::DuplicateSection(SectionId::Environment))
    );
    Ok(())
}

#[test]
fn optional_section_may_be_missing_but_required_section_may_not() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let without_config = remove_section(&encoded, SectionId::Config)?;
    let decoded = IncidentPackage::decode(&without_config)?;
    assert!(decoded.config().is_none());
    assert!(decoded.ui().is_some());

    let without_failure = remove_section(&encoded, SectionId::Failure)?;
    assert_eq!(
        IncidentPackage::decode(&without_failure),
        Err(IncidentCodecError::MissingRequiredSection(
            SectionId::Failure
        ))
    );
    Ok(())
}

#[test]
fn unknown_required_and_optional_section_versions_are_rejected() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let spans = section_spans(&encoded)?;

    let mut environment_v2 = encoded.clone();
    let env = section_span(&environment_v2, SectionId::Environment)?;
    write_bytes(
        &mut environment_v2,
        env.header_offset + 2,
        &2_u16.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut environment_v2)?;
    assert_eq!(
        IncidentPackage::decode(&environment_v2),
        Err(IncidentCodecError::UnsupportedSectionVersion {
            section: SectionId::Environment,
            required: true,
            version: 2,
        })
    );

    let mut config_v2 = encoded.clone();
    let config = section_span(&config_v2, SectionId::Config)?;
    write_bytes(
        &mut config_v2,
        config.header_offset + 2,
        &2_u16.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut config_v2)?;
    assert_eq!(
        IncidentPackage::decode(&config_v2),
        Err(IncidentCodecError::UnsupportedSectionVersion {
            section: SectionId::Config,
            required: false,
            version: 2,
        })
    );

    assert_eq!(spans.len(), 5);
    Ok(())
}

#[test]
fn unknown_wire_schema_and_section_ids_are_rejected() -> TestResult {
    let encoded = sample_package()?.encode()?;

    let mut wire_v2 = encoded.clone();
    write_bytes(&mut wire_v2, 8, &2_u16.to_be_bytes())?;
    common::refresh_checksum(&mut wire_v2)?;
    assert_eq!(
        IncidentPackage::decode(&wire_v2),
        Err(IncidentCodecError::UnsupportedWireVersion(2))
    );

    let mut schema_v2 = encoded.clone();
    write_bytes(&mut schema_v2, 10, &2_u32.to_be_bytes())?;
    common::refresh_checksum(&mut schema_v2)?;
    assert_eq!(
        IncidentPackage::decode(&schema_v2),
        Err(IncidentCodecError::UnsupportedSchemaVersion(2))
    );

    let mut unknown_section = encoded;
    write_bytes(&mut unknown_section, 24, &0x7777_u16.to_be_bytes())?;
    common::refresh_checksum(&mut unknown_section)?;
    assert_eq!(
        IncidentPackage::decode(&unknown_section),
        Err(IncidentCodecError::UnknownSection(0x7777))
    );
    Ok(())
}

#[test]
fn illegal_section_and_field_lengths_are_rejected() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let env = section_span(&encoded, SectionId::Environment)?;

    let mut bad_section_length = encoded.clone();
    write_bytes(
        &mut bad_section_length,
        env.header_offset + 4,
        &u32::MAX.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut bad_section_length)?;
    assert!(matches!(
        IncidentPackage::decode(&bad_section_length),
        Err(IncidentCodecError::InvalidSectionLength {
            section: SectionId::Environment,
            declared: u32::MAX,
            ..
        })
    ));

    let mut bad_field_length = encoded;
    let too_long = u32::try_from(MAX_TEXT_BYTES + 1)?;
    write_bytes(
        &mut bad_field_length,
        env.body_offset,
        &too_long.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut bad_field_length)?;
    assert!(matches!(
        IncidentPackage::decode(&bad_field_length),
        Err(IncidentCodecError::FieldTooLong {
            field: "environment.game.version",
            ..
        })
    ));
    Ok(())
}

#[test]
fn ring_count_over_capacity_is_rejected_without_truncation() -> TestResult {
    let mut encoded = sample_package()?.encode()?;
    let history = section_span(&encoded, SectionId::RecentActions)?;
    write_bytes(&mut encoded, history.body_offset + 12, &4_u32.to_be_bytes())?;
    common::refresh_checksum(&mut encoded)?;
    assert_eq!(
        IncidentPackage::decode(&encoded),
        Err(IncidentCodecError::RingCapacityExceeded {
            capacity: 3,
            actual: 4,
        })
    );
    Ok(())
}

#[test]
fn control_character_and_invalid_utf8_are_rejected() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let env = section_span(&encoded, SectionId::Environment)?;
    let version_value_offset = env.body_offset + 4;

    let mut control = encoded.clone();
    write_bytes(&mut control, version_value_offset + 1, b"\n")?;
    common::refresh_checksum(&mut control)?;
    assert_eq!(
        IncidentPackage::decode(&control),
        Err(IncidentCodecError::ControlCharacter {
            field: "environment.game.version",
        })
    );

    let mut invalid_utf8 = encoded;
    write_bytes(&mut invalid_utf8, version_value_offset, &[0xff])?;
    common::refresh_checksum(&mut invalid_utf8)?;
    assert_eq!(
        IncidentPackage::decode(&invalid_utf8),
        Err(IncidentCodecError::InvalidUtf8 {
            field: "environment.game.version",
        })
    );
    Ok(())
}

#[test]
fn noncanonical_section_order_is_rejected() -> TestResult {
    let encoded = common::minimal_package()?.encode()?;
    let spans = section_spans(&encoded)?;
    let history = spans
        .iter()
        .find(|span| span.id == SectionId::RecentActions)
        .ok_or("history span missing")?;
    let failure = spans
        .iter()
        .find(|span| span.id == SectionId::Failure)
        .ok_or("failure span missing")?;
    let structure = without_checksum(&encoded)?;
    let history_bytes = structure
        .get(history.header_offset..history.end)
        .ok_or("history bytes missing")?;
    let failure_bytes = structure
        .get(failure.header_offset..failure.end)
        .ok_or("failure bytes missing")?;

    let mut reordered = Vec::with_capacity(structure.len());
    reordered.extend_from_slice(
        structure
            .get(..history.header_offset)
            .ok_or("prefix bytes missing")?,
    );
    reordered.extend_from_slice(failure_bytes);
    reordered.extend_from_slice(history_bytes);
    let rebuilt = common::finish_package(reordered)?;
    assert!(matches!(
        IncidentPackage::decode(&rebuilt),
        Err(IncidentCodecError::NonCanonicalSectionOrder { .. })
    ));
    Ok(())
}

#[test]
fn invalid_action_enum_is_rejected() -> TestResult {
    let mut encoded = sample_package()?.encode()?;
    let history = section_span(&encoded, SectionId::RecentActions)?;
    // capacity 4 字节、discarded 8 字节、actionCount 4 字节、首条 sequence 8 字节、时间 8 字节，共 32 字节。
    write_bytes(&mut encoded, history.body_offset + 32, &[0xff])?;
    common::refresh_checksum(&mut encoded)?;
    assert_eq!(
        IncidentPackage::decode(&encoded),
        Err(IncidentCodecError::InvalidEnum {
            field: "action.boundary",
            value: 0xff,
        })
    );
    Ok(())
}
