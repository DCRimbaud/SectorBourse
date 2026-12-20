//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/tests/common/mod.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   为 incident 集成测试构造固定诊断包、解析 wire section 区间并只重算尾部校验和。
//!
//! 边界与不变量：
//!   测试辅助只操作独立内存字节，不访问文件、正式存档或游戏；所有失败返回测试错误。
//!
//! 失败语义：
//!   任何偏移缺失、长度不能表示或校验刷新失败都返回 `io::Error`，避免测试索引 panic。
//!
//! 最近修改：2026-12-19 21:14:57 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(dead_code)]

use sha2::{Digest, Sha256};
use std::io;
use sxb_incident::{
    AbiContext, ActionBoundary, ActionPhase, ActionRecord, BuildContext, BusinessStateEffect,
    ConfigContext, EnvironmentContext, FailureOperation, FailureRecoverability, FailureSemantics,
    FailureSeverity, GameContext, IncidentPackage, ModContext, ProtocolContext, RecentActionRing,
    RedactedText, RetrySemantics, SafeIdentifier, SchemaContext, SectionId, Sha256Digest,
    UiContext, CHECKSUM_LEN, HEADER_LEN,
};

pub type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

#[derive(Clone, Copy, Debug)]
pub struct SectionSpan {
    pub id: SectionId,
    pub header_offset: usize,
    pub body_offset: usize,
    pub body_len: usize,
    pub end: usize,
}

pub fn redacted(value: &str) -> TestResult<RedactedText> {
    Ok(RedactedText::from_untrusted(value)?)
}

pub fn identifier(value: &str) -> TestResult<SafeIdentifier> {
    Ok(SafeIdentifier::new(value)?)
}

pub fn digest(byte: u8) -> Sha256Digest {
    Sha256Digest::from_bytes([byte; 32])
}

pub fn sample_package() -> TestResult<IncidentPackage> {
    package_with_options(true, true, 3, 5)
}

pub fn minimal_package() -> TestResult<IncidentPackage> {
    package_with_options(false, false, 3, 5)
}

pub fn package_with_options(
    include_config: bool,
    include_ui: bool,
    ring_capacity: u32,
    recorded_actions: u64,
) -> TestResult<IncidentPackage> {
    let environment = EnvironmentContext::new(
        GameContext {
            version: redacted("0.97a-RC11")?,
            locale: identifier("en_US")?,
        },
        ModContext {
            mod_id: identifier("sector_bourse")?,
            version: redacted("1.0.0-dev")?,
            build_id: identifier("build-20261219")?,
            load_order: 42,
        },
        BuildContext {
            core_version: redacted("sxb-core/0.1.0")?,
            build_id: identifier("core-0001")?,
            native_hash: digest(0x11),
        },
        AbiContext {
            abi_version: 104,
            minimum_abi_version: 1,
        },
        SchemaContext {
            save_schema_version: 5,
            canonical_encoding_version: 1,
            state_schema_version: 2,
        },
        ProtocolContext {
            protocol_version: 3,
            fingerprint: digest(0x22),
        },
    );
    let config = if include_config {
        Some(ConfigContext {
            config_schema_version: 16,
            scope_source: identifier("luna")?,
            developer_mode: true,
            runtime_policy_version: 9,
        })
    } else {
        None
    };
    let ui = if include_ui {
        Some(UiContext {
            surface: identifier("trading_terminal")?,
            view: identifier("orders")?,
            focused_control: Some(identifier("orders.submit")?),
            last_hit_control: Some(identifier("orders.refresh")?),
        })
    } else {
        None
    };

    let mut ring = RecentActionRing::new(ring_capacity)?;
    for sequence in 1_u64..=recorded_actions {
        let boundary = match sequence % 4 {
            0 => ActionBoundary::SaveBoundary,
            1 => ActionBoundary::UiInput,
            2 => ActionBoundary::JniBoundary,
            _ => ActionBoundary::TickBoundary,
        };
        let action = ActionRecord {
            sequence,
            at_unix_millis: 1_700_000_000_000_u64.saturating_add(sequence),
            boundary,
            action: identifier("diag.action")?,
            phase: ActionPhase::Completed,
            operation_id: identifier("op.retry.1")?,
            attempt_id: u32::try_from(sequence)?,
            outcome_code: Some(identifier("OK")?),
            summary: redacted("bounded diagnostic action")?,
        };
        ring.push(action)?;
    }

    let failure = FailureSemantics::new(
        identifier("INC-20261219-0001")?,
        identifier("SXB-DIAG-FAULT")?,
        identifier("sxb.error.diagnostic")?,
        FailureSeverity::Error,
        FailureRecoverability::ReadOnly,
        BusinessStateEffect::RolledBack,
        FailureOperation {
            operation_id: identifier("op.retry.1")?,
            attempt_id: 2,
        },
        RetrySemantics {
            retryable: true,
            idempotent_replay: true,
            same_operation_id_required: true,
        },
        1_700_000_000_000,
        1_700_000_001_000,
        4,
        redacted("diagnostic summary")?,
    )?;

    Ok(IncidentPackage::new(environment, config, ui, ring, failure))
}

pub fn section_spans(bytes: &[u8]) -> TestResult<Vec<SectionSpan>> {
    let section_count = u16::from_be_bytes(read_array(bytes, 22)?);
    let payload_end = bytes
        .len()
        .checked_sub(CHECKSUM_LEN)
        .ok_or_else(|| invalid("package shorter than checksum"))?;
    let mut position = HEADER_LEN;
    let mut spans = Vec::with_capacity(usize::from(section_count));
    for _ in 0..section_count {
        let header_offset = position;
        let section_code = u16::from_be_bytes(read_array(bytes, header_offset)?);
        let body_len_u32 = u32::from_be_bytes(read_array(
            bytes,
            header_offset
                .checked_add(4)
                .ok_or_else(|| invalid("offset overflow"))?,
        )?);
        let body_offset = header_offset
            .checked_add(8)
            .ok_or_else(|| invalid("section offset overflow"))?;
        let body_len = usize::try_from(body_len_u32)?;
        let end = body_offset
            .checked_add(body_len)
            .ok_or_else(|| invalid("section end overflow"))?;
        if end > payload_end {
            return Err(invalid("section exceeds payload").into());
        }
        let id = SectionId::from_code(section_code)
            .ok_or_else(|| invalid("unknown section in helper"))?;
        spans.push(SectionSpan {
            id,
            header_offset,
            body_offset,
            body_len,
            end,
        });
        position = end;
    }
    Ok(spans)
}

pub fn section_span(bytes: &[u8], id: SectionId) -> TestResult<SectionSpan> {
    section_spans(bytes)?
        .into_iter()
        .find(|span| span.id == id)
        .ok_or_else(|| invalid("section missing").into())
}

pub fn without_checksum(bytes: &[u8]) -> TestResult<Vec<u8>> {
    let end = bytes
        .len()
        .checked_sub(CHECKSUM_LEN)
        .ok_or_else(|| invalid("package shorter than checksum"))?;
    Ok(bytes
        .get(..end)
        .ok_or_else(|| invalid("cannot remove checksum"))?
        .to_vec())
}

pub fn finish_package(mut bytes: Vec<u8>) -> TestResult<Vec<u8>> {
    let total = bytes
        .len()
        .checked_add(CHECKSUM_LEN)
        .ok_or_else(|| invalid("total length overflow"))?;
    let total_u64 = u64::try_from(total)?;
    write_bytes(&mut bytes, 14, &total_u64.to_be_bytes())?;
    let checksum = Sha256::digest(&bytes);
    bytes.extend_from_slice(&checksum);
    Ok(bytes)
}

pub fn refresh_checksum(bytes: &mut [u8]) -> TestResult {
    let prefix_len = bytes
        .len()
        .checked_sub(CHECKSUM_LEN)
        .ok_or_else(|| invalid("package shorter than checksum"))?;
    let digest = Sha256::digest(
        bytes
            .get(..prefix_len)
            .ok_or_else(|| invalid("cannot read checksum prefix"))?,
    );
    let trailer = bytes
        .get_mut(prefix_len..)
        .ok_or_else(|| invalid("cannot write checksum trailer"))?;
    trailer.copy_from_slice(&digest);
    Ok(())
}

pub fn remove_section(encoded: &[u8], id: SectionId) -> TestResult<Vec<u8>> {
    let span = section_span(encoded, id)?;
    let structure = without_checksum(encoded)?;
    let mut rebuilt = Vec::with_capacity(
        structure
            .len()
            .saturating_sub(span.end.saturating_sub(span.header_offset)),
    );
    rebuilt.extend_from_slice(
        structure
            .get(..span.header_offset)
            .ok_or_else(|| invalid("prefix out of bounds"))?,
    );
    rebuilt.extend_from_slice(
        structure
            .get(span.end..)
            .ok_or_else(|| invalid("suffix out of bounds"))?,
    );
    let count = u16::from_be_bytes(read_array(&rebuilt, 22)?);
    let next_count = count
        .checked_sub(1)
        .ok_or_else(|| invalid("count underflow"))?;
    write_bytes(&mut rebuilt, 22, &next_count.to_be_bytes())?;
    finish_package(rebuilt)
}

pub fn duplicate_section(encoded: &[u8], id: SectionId) -> TestResult<Vec<u8>> {
    let span = section_span(encoded, id)?;
    let structure = without_checksum(encoded)?;
    let section = structure
        .get(span.header_offset..span.end)
        .ok_or_else(|| invalid("section bytes missing"))?;
    let mut rebuilt = Vec::with_capacity(structure.len().saturating_add(section.len()));
    rebuilt.extend_from_slice(
        structure
            .get(..span.end)
            .ok_or_else(|| invalid("duplicate prefix out of bounds"))?,
    );
    rebuilt.extend_from_slice(section);
    rebuilt.extend_from_slice(
        structure
            .get(span.end..)
            .ok_or_else(|| invalid("duplicate suffix out of bounds"))?,
    );
    let count = u16::from_be_bytes(read_array(&rebuilt, 22)?);
    let next_count = count
        .checked_add(1)
        .ok_or_else(|| invalid("count overflow"))?;
    write_bytes(&mut rebuilt, 22, &next_count.to_be_bytes())?;
    finish_package(rebuilt)
}

pub fn write_bytes(bytes: &mut [u8], offset: usize, value: &[u8]) -> TestResult {
    let end = offset
        .checked_add(value.len())
        .ok_or_else(|| invalid("write range overflow"))?;
    let target = bytes
        .get_mut(offset..end)
        .ok_or_else(|| invalid("write range out of bounds"))?;
    target.copy_from_slice(value);
    Ok(())
}

pub fn replace_exact(bytes: &mut [u8], old: &[u8], new: &[u8]) -> TestResult<usize> {
    if old.len() != new.len() {
        return Err(invalid("replacement length differs").into());
    }
    let offset = bytes
        .windows(old.len())
        .position(|window| window == old)
        .ok_or_else(|| invalid("replacement source not found"))?;
    write_bytes(bytes, offset, new)?;
    Ok(offset)
}

fn read_array<const N: usize>(bytes: &[u8], offset: usize) -> TestResult<[u8; N]> {
    let end = offset
        .checked_add(N)
        .ok_or_else(|| invalid("read overflow"))?;
    let slice = bytes
        .get(offset..end)
        .ok_or_else(|| invalid("read out of bounds"))?;
    Ok(slice
        .try_into()
        .map_err(|_| invalid("read length mismatch"))?)
}

fn invalid(message: &'static str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}
