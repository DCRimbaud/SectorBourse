//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-risk/tests/margin_reservation_codec.rs
//! Crate：sxb-risk
//!
//! 职责：
//!   验证影子保证金快照的 snake_case canonical JSON、nullable 耦合、固定 fixture、严格字段集合、
//!   非规范文本拒绝、状态哈希、大小上限和有符号 64 位整数边界。
//!
//! 边界与不变量：
//!   测试只处理离线字符串和风险快照，不访问订单、账本、游戏、UI、持久化或 JNI。
//!
//! 已知风险：
//!   冻结兼容向量已覆盖同一 fixture，但尚未接入 typed ABI 或真实 Save；当前证据不证明生产
//!   持久化恢复。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
//! 保证金容量 canonical JSON codec 的严格兼容测试。
//!
//! 测试固定 snake_case 字段顺序、nullable 语义、compact UTF-8、fixture 真值、未知/缺失/重复字段、
//! 非规范排版与转义、身份/状态耦合、held/stateHash 篡改、大小上限和有符号 64 位整数边界。失败时应先
//! 检查 wire schema 是否漂移，再检查解码后的 journal 语义校验是否被绕过。

use sxb_risk::{
    decode_margin_capacity_snapshot, encode_margin_capacity_snapshot, MarginCapacityJournalError,
    MarginCapacityJournalErrorCode, MarginCapacityJournalV1, ReserveRequestV1, SettleCommandV1,
    StockRiskCalculator, StockRiskInputV1, StockRiskPolicyV1, StockRiskResultV1,
    StockRiskSnapshotV1,
};
use sxb_types::{GenerationId, Money};

const ACCOUNT: &str = "acct-margin-codec";
const INSTRUMENT: &str = "eq.margin";
const MAX_JSON_BYTES: usize = 33_554_432;

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::parse("0000000042")?)
}

fn policy() -> Result<StockRiskPolicyV1, Box<dyn std::error::Error>> {
    Ok(StockRiskPolicyV1::current_retail_default()?)
}

fn risk_snapshot(
    tick: i64,
    cash_minor: i64,
    reserved_minor: i64,
) -> Result<StockRiskSnapshotV1, Box<dyn std::error::Error>> {
    let input = StockRiskInputV1::new(
        ACCOUNT.to_owned(),
        policy()?,
        tick,
        Money::from_minor_units(cash_minor),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::from_minor_units(reserved_minor),
        Vec::new(),
    )?;
    match StockRiskCalculator.evaluate(&input) {
        StockRiskResultV1::Available(snapshot) => Ok(*snapshot),
        StockRiskResultV1::Unavailable(reason) => {
            Err(format!("unexpected unavailable risk: {}", reason.as_str()).into())
        }
    }
}

fn journal() -> Result<MarginCapacityJournalV1, Box<dyn std::error::Error>> {
    Ok(MarginCapacityJournalV1::new_for_policy(
        ACCOUNT.to_owned(),
        generation()?,
        &policy()?,
    )?)
}

fn request(
    reservation_id: &str,
    order_id: &str,
    amount_minor: i64,
    command_id: &str,
) -> Result<ReserveRequestV1, Box<dyn std::error::Error>> {
    Ok(ReserveRequestV1::new(
        reservation_id.to_owned(),
        order_id.to_owned(),
        INSTRUMENT.to_owned(),
        Money::from_minor_units(amount_minor),
        4,
        7,
        command_id.to_owned(),
    )?)
}

fn settle(
    reservation_id: &str,
    consumed_minor: i64,
    settlement_tick: i64,
    command_id: &str,
) -> Result<SettleCommandV1, Box<dyn std::error::Error>> {
    Ok(SettleCommandV1::new(
        reservation_id.to_owned(),
        Money::from_minor_units(consumed_minor),
        settlement_tick,
        command_id.to_owned(),
    )?)
}

fn fixture_journal() -> Result<MarginCapacityJournalV1, Box<dyn std::error::Error>> {
    let mut journal = journal()?;
    journal.reserve(
        &request("reservation-a", "order-a", 1_000, "command-reserve-a")?,
        &risk_snapshot(7, 1_000_000, 0)?,
    )?;
    journal.reserve(
        &request("reservation-b", "order-b", 2_000, "command-reserve-b")?,
        &risk_snapshot(7, 1_000_000, 1_000)?,
    )?;
    journal.reserve(
        &request("reservation-c", "order-c", 1_500, "command-reserve-c")?,
        &risk_snapshot(7, 1_000_000, 3_000)?,
    )?;
    journal.settle(&settle("reservation-b", 0, 8, "command-settle-b")?)?;
    journal.settle(&settle("reservation-c", 500, 9, "command-settle-c")?)?;
    Ok(journal)
}

fn canonical_fixture() -> Result<String, Box<dyn std::error::Error>> {
    Ok(encode_margin_capacity_snapshot(
        &fixture_journal()?.snapshot(),
    )?)
}

fn reverse_entries(source: &str) -> Result<String, Box<dyn std::error::Error>> {
    let marker = "\"entries\":[";
    let entries_start = source
        .find(marker)
        .and_then(|index| index.checked_add(marker.len()))
        .ok_or("entries marker is missing")?;
    let tail = &source[entries_start..];
    let entries_length = tail
        .find("],\"total_held_minor_units\"")
        .ok_or("entries terminator is missing")?;
    let entries = &tail[..entries_length];
    let mut objects = Vec::new();
    let mut object_start = None;
    let mut depth = 0_usize;
    for (index, character) in entries.char_indices() {
        if character == '{' {
            if depth == 0 {
                object_start = Some(index);
            }
            depth = depth.saturating_add(1);
        } else if character == '}' {
            depth = depth.saturating_sub(1);
            if depth == 0 {
                let start = object_start.ok_or("entry start is missing")?;
                let end = index.checked_add(1).ok_or("entry end overflows")?;
                objects.push(&entries[start..end]);
            }
        }
    }
    if depth != 0 || objects.len() < 2 {
        return Err("fixture entries are malformed".into());
    }
    objects.reverse();
    let suffix_start = entries_start
        .checked_add(entries_length)
        .ok_or("entries suffix overflows")?;
    Ok(format!(
        "{}{}{}",
        &source[..entries_start],
        objects.join(","),
        &source[suffix_start..]
    ))
}

fn require_error_code<T>(
    result: Result<T, MarginCapacityJournalError>,
    expected: MarginCapacityJournalErrorCode,
) -> Result<(), Box<dyn std::error::Error>> {
    let error = result.err().ok_or("expected codec rejection")?;
    assert_eq!(error.code(), expected);
    Ok(())
}

#[test]
fn fixture_is_exact_and_round_trips_without_change() -> Result<(), Box<dyn std::error::Error>> {
    let fixture = include_str!("../../../fixtures/risk/margin-capacity-journal-v1.json");
    let canonical = canonical_fixture()?;
    assert_eq!(fixture, canonical);

    let decoded = decode_margin_capacity_snapshot(fixture)?;
    assert_eq!(decoded.snapshot(), fixture_journal()?.snapshot());
    assert_eq!(
        encode_margin_capacity_snapshot(&decoded.snapshot())?,
        canonical
    );
    Ok(())
}

#[test]
fn empty_journal_round_trips() -> Result<(), Box<dyn std::error::Error>> {
    let journal = journal()?;
    let canonical = encode_margin_capacity_snapshot(&journal.snapshot())?;
    let decoded = decode_margin_capacity_snapshot(&canonical)?;
    assert_eq!(journal, decoded);
    Ok(())
}

#[test]
fn unknown_missing_and_duplicate_fields_are_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let canonical = canonical_fixture()?;
    let account_field = "\"account_id\":\"acct-margin-codec\"";
    let variants = [
        canonical.replacen('{', "{\"unexpected\":0,", 1),
        canonical.replacen(
            "\"reservation_id\":\"reservation-a\"",
            "\"unexpected\":0,\"reservation_id\":\"reservation-a\"",
            1,
        ),
        canonical.replacen(&format!("{account_field},"), "", 1),
        canonical.replacen("\"settlement_tick\":null,", "", 1),
        canonical.replacen(
            account_field,
            "\"account_id\":\"acct-margin-codec\",\"account_id\":\"acct-margin-codec\"",
            1,
        ),
    ];
    for source in variants {
        let error = decode_margin_capacity_snapshot(&source)
            .err()
            .ok_or("malformed field set was accepted")?;
        assert!(matches!(
            error.code(),
            MarginCapacityJournalErrorCode::InvalidSnapshotJson
                | MarginCapacityJournalErrorCode::NonCanonicalSnapshot
        ));
    }
    Ok(())
}

#[test]
fn noncanonical_order_whitespace_and_escapes_are_rejected() -> Result<(), Box<dyn std::error::Error>>
{
    let canonical = canonical_fixture()?;
    let variants = [
        canonical.replacen(',', ", ", 1),
        canonical.replacen(
            "{\"schema_version\":1,\"canonical_encoding_version\":1",
            "{\"canonical_encoding_version\":1,\"schema_version\":1",
            1,
        ),
        canonical.replacen(
            "\"account_id\":\"acct-margin-codec\"",
            "\"account_id\":\"acct-margin\\u002dcodec\"",
            1,
        ),
    ];
    for source in variants {
        require_error_code(
            decode_margin_capacity_snapshot(&source),
            MarginCapacityJournalErrorCode::NonCanonicalSnapshot,
        )?;
    }
    require_error_code(
        decode_margin_capacity_snapshot(&reverse_entries(&canonical)?),
        MarginCapacityJournalErrorCode::NonCanonicalSnapshot,
    )?;
    Ok(())
}

#[test]
fn generation_status_and_null_coupling_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
    let canonical = canonical_fixture()?;

    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"generation_id\":\"0000000042\"",
            "\"generation_id\":\"42\"",
            1,
        )),
        MarginCapacityJournalErrorCode::InvalidIdentifier,
    )?;
    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"status\":\"HELD\"",
            "\"status\":\"held\"",
            1,
        )),
        MarginCapacityJournalErrorCode::InvalidSnapshotJson,
    )?;
    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"settlement_tick\":null",
            "\"settlement_tick\":7",
            1,
        )),
        MarginCapacityJournalErrorCode::InvalidEntry,
    )?;
    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"settlement_tick\":8",
            "\"settlement_tick\":null",
            1,
        )),
        MarginCapacityJournalErrorCode::InvalidEntry,
    )?;
    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"settle_command_id\":\"command-settle-b\"",
            "\"settle_command_id\":null",
            1,
        )),
        MarginCapacityJournalErrorCode::InvalidEntry,
    )?;
    Ok(())
}

#[test]
fn total_hash_and_schema_tampering_are_rejected() -> Result<(), Box<dyn std::error::Error>> {
    let canonical = canonical_fixture()?;
    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"total_held_minor_units\":1000",
            "\"total_held_minor_units\":1001",
            1,
        )),
        MarginCapacityJournalErrorCode::TotalHeldMismatch,
    )?;
    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"state_hash\":\"629e",
            "\"state_hash\":\"529e",
            1,
        )),
        MarginCapacityJournalErrorCode::StateHashMismatch,
    )?;
    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"schema_version\":1",
            "\"schema_version\":2",
            1,
        )),
        MarginCapacityJournalErrorCode::UnsupportedSnapshotVersion,
    )?;
    Ok(())
}

#[test]
fn oversized_input_is_rejected_before_parsing() -> Result<(), Box<dyn std::error::Error>> {
    let oversized = " ".repeat(MAX_JSON_BYTES.saturating_add(1));
    require_error_code(
        decode_margin_capacity_snapshot(&oversized),
        MarginCapacityJournalErrorCode::SnapshotTooLarge,
    )
}

#[test]
fn java_long_boundaries_round_trip_and_overflow_is_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut journal = journal()?;
    let request = ReserveRequestV1::new(
        "reservation-max".to_owned(),
        "order-max".to_owned(),
        INSTRUMENT.to_owned(),
        Money::from_minor_units(i64::MAX),
        i64::MAX,
        i64::MAX,
        "command-max".to_owned(),
    )?;
    journal.reserve(&request, &risk_snapshot(i64::MAX, i64::MAX, 0)?)?;
    let canonical = encode_margin_capacity_snapshot(&journal.snapshot())?;
    let decoded = decode_margin_capacity_snapshot(&canonical)?;
    assert_eq!(journal, decoded);

    require_error_code(
        decode_margin_capacity_snapshot(&canonical.replacen(
            "\"account_ledger_version\":9223372036854775807",
            "\"account_ledger_version\":9223372036854775808",
            1,
        )),
        MarginCapacityJournalErrorCode::InvalidSnapshotJson,
    )
}
