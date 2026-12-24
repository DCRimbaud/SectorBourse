//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-codec-fuzz/src/lib.rs
//! Crate：sxb-codec-fuzz
//!
//! 职责：
//!   为生产 Rust 编解码入口提供共享的覆盖引导 fuzz 驱动，统一验证“任意输入不得 panic”
//!   以及“成功解码的值必须可规范重编码并稳定往返”这两条不变量。
//!
//! 边界与不变量：
//!   本 crate 只存在于测试与 fuzz 许可范围，不访问文件、游戏 API、JNI 或存档；
//!   所有输入都按不可信数据对待，超过 fuzz 物理边界的输入直接跳过。
//!
//! 已知风险：
//!   覆盖引导 fuzz 只证明当前观察窗口内的失败不可达，不替代固定种子矩阵、真实 Campaign
//!   或磁盘故障验收；诊断包与协议头的有效种子仍需要在目标机上执行 Fuzz 才能覆盖。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::expect_used, clippy::panic, clippy::unwrap_used)]

use std::collections::BTreeMap;
use std::convert::Infallible;
use std::fmt::Debug;
use std::sync::OnceLock;
use sxb_application::pending_public_events::PublicEventStoreV1;
use sxb_application::{
    decode_history_part, decode_host_runtime_bootstrap_json,
    decode_live_cash_stock_initialize_json, decode_live_cash_stock_snapshot,
    decode_live_external_quotes_array_json, decode_live_market_state,
    decode_live_quotes_array_json, decode_market_impact_policy, decode_market_session_clock,
    decode_opening_journal, decode_runtime_fill_market_part,
    decode_runtime_fill_portfolio_snapshot, decode_runtime_fill_snapshot,
    decode_rust_authority_save_snapshot, decode_sector_bourse_journal, decode_wallet_journal,
    encode_live_cash_stock_snapshot, encode_live_market_state, encode_market_impact_policy,
    encode_market_session_clock, encode_opening_journal, encode_runtime_fill_market_part,
    encode_runtime_fill_portfolio_snapshot, encode_runtime_fill_snapshot,
    encode_rust_authority_save_snapshot, encode_sector_bourse_journal, encode_wallet_journal,
    CampaignStartConfigurationV1, LiveMarketPriceHistoryV1, OfficialCloseHistoryV1,
};
use sxb_corporate::{
    decode_company_catalog, decode_company_day_snapshot, decode_company_lifecycle_snapshot,
    decode_dividend_runtime_snapshot, decode_industry_disruption_ledger,
    decode_ipo_application_book_snapshot, encode_company_catalog, encode_company_day_snapshot,
    encode_company_lifecycle_snapshot, encode_dividend_runtime_snapshot,
    encode_industry_disruption_ledger, encode_ipo_application_book_snapshot,
};
use sxb_flight_recorder::{
    decode_snapshot as decode_flight_snapshot, encode_snapshot as encode_flight_snapshot,
    BoundaryRecord, FlightRecorder, MonotonicTimestamp, RecordKind, Stage, StateHash,
};
use sxb_funds::{
    decode_fund_book, decode_fund_runtime_snapshot, encode_fund_book, encode_fund_runtime_snapshot,
};
use sxb_incident::{
    validate_offline, AbiContext, ActionBoundary, ActionPhase, ActionRecord, BuildContext,
    BusinessStateEffect, ConfigContext, EnvironmentContext, FailureOperation,
    FailureRecoverability, FailureSemantics, FailureSeverity, GameContext, IncidentPackage,
    ModContext, ProtocolContext, RecentActionRing, RedactedText, RetrySemantics, SafeIdentifier,
    SchemaContext, Sha256Digest, UiContext,
};
use sxb_ledger::{
    decode_snapshot as decode_ledger_snapshot, decode_transaction_json,
    encode_snapshot as encode_ledger_snapshot, encode_transaction_json,
};
use sxb_market::decode_participant_market_context_v1;
use sxb_orders::{decode_order_snapshot, encode_order_snapshot};
use sxb_positions::{decode_position_snapshot, encode_position_snapshot};
use sxb_products::{
    decode_commodity_contract_book, decode_commodity_quotes, decode_product_catalog,
    encode_commodity_contract_book, encode_commodity_quotes, encode_product_catalog,
};
use sxb_protocol::{
    decode_envelope, decode_handshake, decode_payload_fragment, decode_read_only_market_quote,
    decode_small_frame, decode_stream_frame, decode_stream_frames, encode_envelope,
    encode_handshake, encode_payload_fragment, encode_read_only_market_quote, encode_small_frame,
    Handshake, PayloadFragment, ReadOnlyMarketQuote, SmallFrame, StreamDecoder,
};
use sxb_risk::{
    decode_circuit_breaker_state, decode_liquidation_confirmation_state,
    decode_liquidation_plan_snapshot, decode_margin_capacity_snapshot,
    encode_circuit_breaker_state, encode_liquidation_confirmation_state,
    encode_liquidation_plan_snapshot, encode_margin_capacity_snapshot,
    StockBorrowContractSnapshotV1, StockBorrowPoolSnapshotV1,
};
use sxb_settlement::{
    decode_termination_event_snapshot, decode_termination_execution_plan,
    decode_termination_execution_queue, decode_termination_liquidity_quote,
    decode_termination_price_record, decode_termination_settlement_command,
    decode_termination_settlement_result, decode_termination_store_snapshot,
    encode_termination_event_snapshot, encode_termination_execution_plan,
    encode_termination_execution_queue, encode_termination_liquidity_quote,
    encode_termination_price_record, encode_termination_settlement_command,
    encode_termination_settlement_result, encode_termination_store_snapshot,
    TerminationExecutionPlanRefV1, TerminationPriceRecordV1,
};
use sxb_short::{decode_short_position_book_snapshot, encode_short_position_book_snapshot};
use sxb_snapshot_vnext::{
    decode_single_key_snapshot_text_with_limits, decode_single_key_snapshot_to_with_limits,
    decode_single_key_snapshot_with_limits, encode_single_key_snapshot, encode_snapshot,
    SingleKeySnapshotLimits, SnapshotLimits, SnapshotManifest, SnapshotOptions,
};
use sxb_statestore::{
    decode_accounts_part, decode_domain_placeholder, decode_manifest, decode_root,
    decode_save_attempt_recovery, encode_accounts_part, encode_domain_placeholder, encode_manifest,
    encode_root, encode_save_attempt_recovery, GenerationDomain,
};

/// fuzz 输入物理上限，避免单个样本触发无意义的超大内存占用。
pub const MAX_FUZZ_BYTES: usize = 512 * 1024;

const RECORD_JSON: &str =
    include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json");
const PLAN_JSON: &str =
    include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json");
const APPLICATION_SEEDS: &[&str] = &[
    include_str!("../../../fixtures/journal/sector-bourse-journal-v2-bindings.json"),
    include_str!("../../../fixtures/journal/wallet-journal-v1.json"),
    include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json"),
    include_str!("../../../fixtures/fill/runtime-fill-snapshot-v1.json"),
    include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json"),
];
const DOMAIN_SEEDS: &[&str] = &[
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json"),
    include_str!("../../../fixtures/ledger/ledger-fill-base-snapshot-v1.json"),
    include_str!("../../../fixtures/order/order-snapshot-v1.json"),
    include_str!("../../../fixtures/position/position-v1.json"),
    include_str!("../../../fixtures/risk/margin-capacity-journal-v1.json"),
    include_str!("../../../fixtures/statestore/root-envelope-v1.json"),
];
const SETTLEMENT_SEEDS: &[&str] = &[
    include_str!("../../../fixtures/settlement/termination-settlement-cashflow-v1.json"),
    include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json"),
    RECORD_JSON,
    PLAN_JSON,
];

/// 用原始字节与内建有效种子变异驱动 sxb-application JSON 解码入口。
pub fn exercise_application_fuzz(data: &[u8]) {
    if let Ok(source) = std::str::from_utf8(data) {
        exercise_application_json(source);
    }
    if let Some(candidate) = mutate_seed(APPLICATION_SEEDS, data) {
        exercise_application_json(&candidate);
    }
}

/// 用原始字节与内建有效种子变异驱动领域 JSON 解码入口。
pub fn exercise_domain_fuzz(data: &[u8]) {
    if let Ok(source) = std::str::from_utf8(data) {
        exercise_domain_json(source);
    }
    if let Some(candidate) = mutate_seed(DOMAIN_SEEDS, data) {
        exercise_domain_json(&candidate);
    }
}

/// 用原始字节与内建有效种子变异驱动结算 JSON 解码入口。
pub fn exercise_settlement_fuzz(data: &[u8]) {
    if let Ok(source) = std::str::from_utf8(data) {
        exercise_settlement_json(source);
    }
    if let Some(candidate) = mutate_seed(SETTLEMENT_SEEDS, data) {
        exercise_settlement_json(&candidate);
    }
}

/// 用 UTF-8 文本驱动 sxb-application 的公开 JSON 解码入口。
pub fn exercise_application_json(source: &str) {
    if source.len() > MAX_FUZZ_BYTES {
        return;
    }
    check_text_roundtrip(
        "sector_bourse_journal",
        source,
        decode_sector_bourse_journal,
        encode_sector_bourse_journal,
    );
    check_text_roundtrip(
        "wallet_journal",
        source,
        decode_wallet_journal,
        encode_wallet_journal,
    );
    check_text_roundtrip(
        "opening_journal",
        source,
        decode_opening_journal,
        encode_opening_journal,
    );
    check_text_roundtrip(
        "live_cash_stock_snapshot",
        source,
        decode_live_cash_stock_snapshot,
        encode_live_cash_stock_snapshot,
    );
    check_text_roundtrip(
        "market_session_clock",
        source,
        decode_market_session_clock,
        encode_market_session_clock,
    );
    check_text_roundtrip(
        "market_impact_policy",
        source,
        decode_market_impact_policy,
        encode_market_impact_policy,
    );
    check_text_roundtrip(
        "live_market_state",
        source,
        decode_live_market_state,
        encode_live_market_state,
    );
    check_text_roundtrip(
        "runtime_fill_snapshot",
        source,
        decode_runtime_fill_snapshot,
        encode_runtime_fill_snapshot,
    );
    check_text_roundtrip(
        "runtime_fill_portfolio_snapshot",
        source,
        decode_runtime_fill_portfolio_snapshot,
        encode_runtime_fill_portfolio_snapshot,
    );
    check_text_roundtrip(
        "runtime_fill_market_part",
        source,
        decode_runtime_fill_market_part,
        encode_runtime_fill_market_part,
    );
    check_text_roundtrip(
        "rust_authority_save_snapshot",
        source,
        decode_rust_authority_save_snapshot,
        encode_rust_authority_save_snapshot,
    );
    check_text_roundtrip(
        "live_market_price_history",
        source,
        LiveMarketPriceHistoryV1::decode_canonical,
        LiveMarketPriceHistoryV1::encode_canonical,
    );
    check_text_roundtrip(
        "official_close_snapshot",
        source,
        OfficialCloseHistoryV1::decode_canonical,
        OfficialCloseHistoryV1::encode_canonical,
    );
    check_text_roundtrip(
        "public_event_store",
        source,
        PublicEventStoreV1::decode_snapshot,
        PublicEventStoreV1::encode_snapshot,
    );
    if let Ok(value) = CampaignStartConfigurationV1::decode_binary(source.as_bytes()) {
        if let Ok(encoded) = value.encode_binary() {
            let _ = CampaignStartConfigurationV1::decode_binary(&encoded);
        }
    }
    if let Ok(value) = decode_history_part(source) {
        let _ = value;
    }
    if let Ok(value) = decode_host_runtime_bootstrap_json(source) {
        let _ = value;
    }
    if let Ok(value) = decode_live_cash_stock_initialize_json(source) {
        let _ = value;
    }
    if let Ok(value) = decode_live_quotes_array_json(source) {
        let _ = value;
    }
    let empty_day_consumed = BTreeMap::new();
    if let Ok(value) = decode_live_external_quotes_array_json(source, &empty_day_consumed) {
        let _ = value;
    }
}

/// 用 UTF-8 文本驱动公司、资金、账本、订单、风险、产品和旧状态域的公开解码入口。
pub fn exercise_domain_json(source: &str) {
    if source.len() > MAX_FUZZ_BYTES {
        return;
    }
    check_text_roundtrip(
        "company_lifecycle_snapshot",
        source,
        decode_company_lifecycle_snapshot,
        encode_company_lifecycle_snapshot,
    );
    check_text_roundtrip(
        "company_catalog",
        source,
        decode_company_catalog,
        encode_company_catalog,
    );
    check_text_roundtrip(
        "company_day_snapshot",
        source,
        decode_company_day_snapshot,
        encode_company_day_snapshot,
    );
    check_text_roundtrip(
        "dividend_runtime_snapshot",
        source,
        decode_dividend_runtime_snapshot,
        encode_dividend_runtime_snapshot,
    );
    check_text_roundtrip(
        "ipo_application_book_snapshot",
        source,
        decode_ipo_application_book_snapshot,
        encode_ipo_application_book_snapshot,
    );
    check_text_roundtrip(
        "industry_disruption_ledger",
        source,
        decode_industry_disruption_ledger,
        encode_industry_disruption_ledger,
    );
    check_text_roundtrip("fund_book", source, decode_fund_book, encode_fund_book);
    check_text_roundtrip(
        "fund_runtime_snapshot",
        source,
        decode_fund_runtime_snapshot,
        encode_fund_runtime_snapshot,
    );
    check_text_roundtrip(
        "ledger_snapshot",
        source,
        decode_ledger_snapshot,
        encode_ledger_snapshot,
    );
    check_text_roundtrip(
        "ledger_transaction",
        source,
        decode_transaction_json,
        encode_transaction_json,
    );
    check_text_roundtrip(
        "order_snapshot",
        source,
        decode_order_snapshot,
        encode_order_snapshot,
    );
    check_text_roundtrip(
        "position_snapshot",
        source,
        decode_position_snapshot,
        encode_position_snapshot,
    );
    check_text_roundtrip(
        "short_position_book_snapshot",
        source,
        decode_short_position_book_snapshot,
        encode_short_position_book_snapshot,
    );
    check_text_roundtrip("product_catalog", source, decode_product_catalog, |value| {
        encode_product_catalog(value.catalog())
    });
    check_text_roundtrip(
        "commodity_quotes",
        source,
        decode_commodity_quotes,
        encode_commodity_quotes,
    );
    check_text_roundtrip(
        "commodity_contract_book",
        source,
        decode_commodity_contract_book,
        encode_commodity_contract_book,
    );
    check_text_roundtrip(
        "circuit_breaker_state",
        source,
        decode_circuit_breaker_state,
        encode_circuit_breaker_state,
    );
    check_text_roundtrip(
        "liquidation_confirmation_state",
        source,
        decode_liquidation_confirmation_state,
        encode_liquidation_confirmation_state,
    );
    check_text_roundtrip(
        "liquidation_plan_snapshot",
        source,
        decode_liquidation_plan_snapshot,
        |value| encode_liquidation_plan_snapshot(value.plan()),
    );
    check_text_roundtrip(
        "margin_capacity_snapshot",
        source,
        decode_margin_capacity_snapshot,
        |value| encode_margin_capacity_snapshot(&value.snapshot()),
    );
    check_text_roundtrip(
        "stock_borrow_contract_snapshot",
        source,
        StockBorrowContractSnapshotV1::decode,
        |value: &StockBorrowContractSnapshotV1| {
            Ok::<String, Infallible>(value.canonical_json().to_owned())
        },
    );
    check_text_roundtrip(
        "stock_borrow_pool_snapshot",
        source,
        StockBorrowPoolSnapshotV1::decode,
        |value: &StockBorrowPoolSnapshotV1| {
            Ok::<String, Infallible>(value.canonical_json().to_owned())
        },
    );
    check_text_roundtrip(
        "accounts_part",
        source,
        decode_accounts_part,
        encode_accounts_part,
    );
    check_text_roundtrip("root_envelope", source, decode_root, |value| {
        Ok::<String, Infallible>(encode_root(value))
    });
    check_text_roundtrip("generation_manifest", source, decode_manifest, |value| {
        Ok::<String, Infallible>(encode_manifest(value))
    });
    check_text_roundtrip(
        "domain_placeholder",
        source,
        |value| decode_domain_placeholder(value, GenerationDomain::History),
        |_| encode_domain_placeholder(GenerationDomain::History),
    );
    check_text_roundtrip(
        "save_attempt_recovery",
        source,
        decode_save_attempt_recovery,
        |value| Ok::<String, Infallible>(encode_save_attempt_recovery(value)),
    );
    if let Ok(value) = decode_participant_market_context_v1(source) {
        let _ = value;
    }
}

/// 用 UTF-8 文本驱动终止结算域的全部公开编解码入口。
pub fn exercise_settlement_json(source: &str) {
    if source.len() > MAX_FUZZ_BYTES {
        return;
    }
    check_text_roundtrip(
        "termination_event_snapshot",
        source,
        decode_termination_event_snapshot,
        encode_termination_event_snapshot,
    );
    check_text_roundtrip(
        "termination_price_record",
        source,
        decode_termination_price_record,
        encode_termination_price_record,
    );
    check_text_roundtrip(
        "termination_liquidity_quote",
        source,
        decode_termination_liquidity_quote,
        encode_termination_liquidity_quote,
    );
    check_text_roundtrip(
        "termination_settlement_command",
        source,
        decode_termination_settlement_command,
        encode_termination_settlement_command,
    );
    check_text_roundtrip(
        "termination_settlement_result",
        source,
        decode_termination_settlement_result,
        encode_termination_settlement_result,
    );
    check_text_roundtrip(
        "termination_store_snapshot",
        source,
        decode_termination_store_snapshot,
        encode_termination_store_snapshot,
    );
    let Some(context) = settlement_context() else {
        return;
    };
    check_text_roundtrip(
        "termination_execution_plan",
        source,
        |value| decode_termination_execution_plan(value, &context.record),
        encode_termination_execution_plan,
    );
    check_text_roundtrip(
        "termination_execution_queue",
        source,
        |value| decode_termination_execution_queue(value, &context.plan, &context.record),
        encode_termination_execution_queue,
    );
}

/// 用任意字节驱动协议帧、流帧、单 key 快照和诊断域的公开解码入口。
pub fn exercise_binary_bytes(bytes: &[u8]) {
    if bytes.len() > MAX_FUZZ_BYTES {
        return;
    }
    check_binary_roundtrip("protocol_envelope", bytes, decode_envelope, encode_envelope);
    check_binary_roundtrip(
        "protocol_handshake",
        bytes,
        decode_handshake,
        encode_handshake,
    );
    check_binary_roundtrip(
        "protocol_small_frame",
        bytes,
        decode_small_frame,
        encode_small_frame,
    );
    check_binary_roundtrip(
        "protocol_read_only_quote",
        bytes,
        decode_read_only_market_quote,
        encode_read_only_market_quote,
    );
    check_binary_roundtrip(
        "protocol_payload_fragment",
        bytes,
        decode_payload_fragment,
        encode_payload_fragment,
    );
    if let Ok(envelope) = decode_stream_frame(bytes, MAX_FUZZ_BYTES) {
        let _ = sxb_protocol::encode_stream_frame(&envelope);
    }
    if let Ok(frames) = decode_stream_frames(bytes, MAX_FUZZ_BYTES) {
        for frame in frames {
            let _ = sxb_protocol::encode_stream_frame(&frame);
        }
    }
    let split = bytes.len().saturating_div(2);
    let mut stream = StreamDecoder::new(MAX_FUZZ_BYTES);
    if let Ok(before) = stream.feed(&bytes[..split]) {
        let _ = before;
        if stream.feed(&bytes[split..]).is_ok() {
            let _ = stream.finish();
        }
    }
    check_binary_roundtrip(
        "snapshot_manifest",
        bytes,
        |source| SnapshotManifest::decode_with_limits(source, snapshot_limits()),
        SnapshotManifest::encode,
    );
    check_binary_roundtrip(
        "single_key_snapshot",
        bytes,
        |source| decode_single_key_snapshot_with_limits(source, single_key_limits()),
        |value| {
            encode_single_key_snapshot(value.metadata().core_build_id(), value.state())
                .map(|encoded| encoded.envelope().to_vec())
        },
    );
    let mut streamed = Vec::new();
    if decode_single_key_snapshot_to_with_limits(bytes, single_key_limits(), &mut streamed).is_ok()
    {
        let _ = streamed;
    }
    check_binary_roundtrip(
        "flight_snapshot",
        bytes,
        decode_flight_snapshot,
        encode_flight_snapshot,
    );
    check_binary_roundtrip(
        "incident_package",
        bytes,
        IncidentPackage::decode,
        IncidentPackage::encode,
    );
    if let Ok(report) = validate_offline(bytes) {
        let _ = report;
    }
    if let Ok(source) = std::str::from_utf8(bytes) {
        if source.len() <= MAX_FUZZ_BYTES {
            check_text_roundtrip(
                "single_key_snapshot_text",
                source,
                |value| decode_single_key_snapshot_text_with_limits(value, single_key_limits()),
                |value| {
                    encode_single_key_snapshot(value.metadata().core_build_id(), value.state())?
                        .to_storage_string()
                },
            );
        }
    }
}

/// 覆盖引导 fuzz 的二进制驱动：先测原始输入，再对固定有效种子执行受控变异。
pub fn exercise_binary_fuzz(data: &[u8]) {
    if data.len() > MAX_FUZZ_BYTES {
        return;
    }
    exercise_binary_bytes(data);
    let seeds = binary_seeds();
    if seeds.is_empty() {
        return;
    }
    let selector = data.first().copied().unwrap_or(0);
    let seed_index = bounded_index(usize::from(selector), seeds.len());
    if let Some(seed) = seeds.get(seed_index) {
        let mutated = mutate_bytes(seed, data.get(1..).unwrap_or(&[]));
        exercise_binary_bytes(&mutated);
    }
    if let Some(text) = single_key_text_seed() {
        let mutated = mutate_bytes(text.as_bytes(), data);
        exercise_binary_bytes(&mutated);
    }
}

struct SettlementContext {
    plan: TerminationExecutionPlanRefV1,
    record: TerminationPriceRecordV1,
}

fn settlement_context() -> Option<SettlementContext> {
    let record = decode_termination_price_record(fixture(RECORD_JSON)).ok()?;
    let plan = decode_termination_execution_plan(fixture(PLAN_JSON), &record).ok()?;
    let reference = plan.reference().ok()?;
    Some(SettlementContext {
        plan: reference,
        record,
    })
}

fn fixture(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn check_text_roundtrip<T, D, E, DecodeError, EncodeError>(
    label: &str,
    source: &str,
    decode: D,
    encode: E,
) where
    T: PartialEq + Debug,
    D: Fn(&str) -> Result<T, DecodeError>,
    E: Fn(&T) -> Result<String, EncodeError>,
    DecodeError: Debug,
    EncodeError: Debug,
{
    let value = match decode(source) {
        Ok(value) => value,
        Err(_) => return,
    };
    let encoded = match encode(&value) {
        Ok(encoded) => encoded,
        Err(error) => panic!("{label}: decoded value could not be re-encoded: {error:?}"),
    };
    let decoded = match decode(&encoded) {
        Ok(decoded) => decoded,
        Err(error) => panic!("{label}: canonical re-encoding was rejected: {error:?}"),
    };
    assert_eq!(
        value, decoded,
        "{label}: canonical roundtrip changed decoded value"
    );
    let encoded_again = match encode(&decoded) {
        Ok(encoded) => encoded,
        Err(error) => panic!("{label}: roundtripped value could not be re-encoded: {error:?}"),
    };
    assert_eq!(
        encoded, encoded_again,
        "{label}: canonical re-encoding was not idempotent"
    );
}

fn check_binary_roundtrip<T, D, E, DecodeError, EncodeError>(
    label: &str,
    source: &[u8],
    decode: D,
    encode: E,
) where
    T: PartialEq + Debug,
    D: Fn(&[u8]) -> Result<T, DecodeError>,
    E: Fn(&T) -> Result<Vec<u8>, EncodeError>,
    DecodeError: Debug,
    EncodeError: Debug,
{
    let value = match decode(source) {
        Ok(value) => value,
        Err(_) => return,
    };
    let encoded = match encode(&value) {
        Ok(encoded) => encoded,
        Err(error) => panic!("{label}: decoded value could not be re-encoded: {error:?}"),
    };
    let decoded = match decode(&encoded) {
        Ok(decoded) => decoded,
        Err(error) => panic!("{label}: canonical re-encoding was rejected: {error:?}"),
    };
    assert_eq!(
        value, decoded,
        "{label}: canonical roundtrip changed decoded value"
    );
    let encoded_again = match encode(&decoded) {
        Ok(encoded) => encoded,
        Err(error) => panic!("{label}: roundtripped value could not be re-encoded: {error:?}"),
    };
    assert_eq!(
        encoded, encoded_again,
        "{label}: canonical re-encoding was not idempotent"
    );
}

fn mutate_bytes(seed: &[u8], control: &[u8]) -> Vec<u8> {
    if seed.is_empty() {
        return seed.to_vec();
    }
    if control.is_empty() {
        return seed.to_vec();
    }
    let mut output = seed.to_vec();
    let count = control.len().min(12);
    for index in 0..count {
        if output.is_empty() {
            break;
        }
        let selector = control[index];
        let slot = bounded_index(usize::from(selector), output.len());
        let replacement = control[bounded_index(index.wrapping_add(1), control.len())];
        match index % 4 {
            0 => output[slot] ^= replacement.wrapping_add(1),
            1 => output[slot] = replacement,
            2 => {
                if output.len() > 1 {
                    let _ = output.remove(slot);
                }
            }
            _ => output.insert(slot, replacement),
        }
        if output.len() > MAX_FUZZ_BYTES {
            output.truncate(MAX_FUZZ_BYTES);
        }
    }
    output
}

fn mutate_seed(seeds: &[&str], control: &[u8]) -> Option<String> {
    if seeds.is_empty() {
        return None;
    }
    let selector = control.first().copied().unwrap_or(0);
    let seed = seeds.get(bounded_index(usize::from(selector), seeds.len()))?;
    Some(mutate_text(seed, control.get(1..).unwrap_or(&[])))
}

fn mutate_text(seed: &str, control: &[u8]) -> String {
    const TOKENS: &[u8] = b"\"\\{}[]:,01x \t\n";
    let mut characters: Vec<char> = seed.chars().collect();
    if characters.is_empty() || control.is_empty() {
        return seed.to_owned();
    }
    let operations = usize::from(control[0] % 6).saturating_add(1);
    let mut cursor = 1_usize;
    for operation_index in 0..operations {
        if cursor >= control.len() || characters.is_empty() {
            break;
        }
        let operation = control[cursor] % 5;
        cursor = cursor.saturating_add(1);
        let mut value = 0_usize;
        for _ in 0..4 {
            value = value.rotate_left(7);
            if let Some(byte) = control.get(cursor) {
                value ^= usize::from(*byte);
                cursor = cursor.saturating_add(1);
            } else {
                value ^= operation_index;
            }
        }
        let index = bounded_index(value, characters.len());
        match operation {
            0 => characters.truncate(index),
            1 => {
                let width = (value.rotate_right(8) % 8).saturating_add(1);
                let end = index.saturating_add(width).min(characters.len());
                let _ = characters.drain(index..end);
            }
            2 => {
                let token_index = bounded_index(value, TOKENS.len());
                let token = TOKENS.get(token_index).copied().unwrap_or(b'?');
                characters.insert(index, char::from(token));
            }
            3 => {
                let token_index = bounded_index(value, TOKENS.len());
                let token = TOKENS.get(token_index).copied().unwrap_or(b'?');
                if let Some(slot) = characters.get_mut(index) {
                    *slot = char::from(token);
                }
            }
            _ => {
                let width = (value.rotate_right(8) % 8).saturating_add(1);
                let end = index.saturating_add(width).min(characters.len());
                let duplicate: Vec<char> = characters.get(index..end).unwrap_or(&[]).to_vec();
                characters.splice(index..index, duplicate);
            }
        }
    }
    characters.into_iter().collect()
}

fn bounded_index(value: usize, length: usize) -> usize {
    if length == 0 {
        return 0;
    }
    value.checked_rem(length).unwrap_or(0)
}

fn single_key_limits() -> SingleKeySnapshotLimits {
    let limit = u64::try_from(MAX_FUZZ_BYTES).unwrap_or(u64::MAX);
    SingleKeySnapshotLimits::default()
        .with_max_state_bytes(limit)
        .with_max_compressed_bytes(limit)
        .with_max_envelope_bytes(limit)
}

fn snapshot_limits() -> SnapshotLimits {
    let limit = u64::try_from(MAX_FUZZ_BYTES).unwrap_or(u64::MAX);
    let encoded_limit = u32::try_from(MAX_FUZZ_BYTES.saturating_mul(2)).unwrap_or(u32::MAX);
    SnapshotLimits::default()
        .with_max_payload_bytes(limit)
        .with_max_compressed_payload_bytes(limit)
        .with_max_chunk_count(1024)
        .with_max_encoded_block_bytes(encoded_limit)
        .with_max_manifest_bytes(MAX_FUZZ_BYTES)
}

fn binary_seeds() -> &'static Vec<Vec<u8>> {
    static SEEDS: OnceLock<Vec<Vec<u8>>> = OnceLock::new();
    SEEDS.get_or_init(build_binary_seeds)
}

fn build_binary_seeds() -> Vec<Vec<u8>> {
    let mut seeds = Vec::new();
    if let Ok(wire) = encode_handshake(&Handshake::fixed()) {
        seeds.push(wire);
    }
    let mut request = sxb_protocol::RequestEnvelopeV1T::default();
    request.operation = sxb_protocol::LiveOperation::CLOSE;
    request.body = sxb_protocol::OperationRequestLowT::SxbOp008CloseRequestV1(Box::default());
    let small = SmallFrame {
        message_id: 1,
        correlation_id: 2,
        kind: 1,
        flags: 0,
        operation: sxb_protocol::LiveOperation::CLOSE,
        direction: sxb_protocol::FrameDirection::Request,
        schema_version: u32::from(sxb_protocol::SCHEMA_VERSION),
        request: Some(Box::new(request)),
        response: None,
    };
    if let Ok(wire) = encode_small_frame(&small) {
        seeds.push(wire);
    }
    let quote = ReadOnlyMarketQuote {
        instrument_id: "equity:alpha".to_owned(),
        game_day: 12,
        state_generation: 42,
        best_bid_minor_units: 1250,
        best_ask_minor_units: 1260,
        last_price_minor_units: 1255,
        quote_hash: [0x11; 32],
    };
    if let Ok(wire) = encode_read_only_market_quote(&quote) {
        seeds.push(wire);
    }
    let fragment = PayloadFragment {
        transfer_id: "transfer-a".to_owned(),
        total_bytes: 32,
        payload_offset: 0,
        chunk_index: 0,
        chunk_count: 1,
        payload_sha256: [0x22; 32],
        chunk: vec![0x33; 32],
        operation: sxb_protocol::LiveOperation::CLOSE,
        direction: sxb_protocol::FrameDirection::Request,
        schema_version: u32::from(sxb_protocol::SCHEMA_VERSION),
    };
    if let Ok(wire) = encode_payload_fragment(&fragment) {
        seeds.push(wire);
    }
    if let Ok(encoded) = encode_snapshot(
        "sxb-fuzz",
        b"sector bourse state seed",
        SnapshotOptions::new(1024),
    ) {
        seeds.push(encoded.manifest_bytes().to_vec());
    }
    if let Ok(encoded) = encode_single_key_snapshot("sxb-fuzz", b"sector bourse state seed") {
        seeds.push(encoded.envelope().to_vec());
    }
    if let Some(snapshot) = flight_recorder_seed() {
        seeds.push(snapshot);
    }
    if let Some(package) = incident_seed() {
        seeds.push(package);
    }
    seeds
}

fn single_key_text_seed() -> Option<&'static str> {
    static TEXT: OnceLock<Option<String>> = OnceLock::new();
    TEXT.get_or_init(|| {
        encode_single_key_snapshot("sxb-fuzz", b"sector bourse state seed")
            .ok()
            .and_then(|encoded| encoded.to_storage_string().ok())
    })
    .as_deref()
}

fn flight_recorder_seed() -> Option<Vec<u8>> {
    let mut recorder = FlightRecorder::new(4).ok()?;
    recorder
        .record(BoundaryRecord {
            kind: RecordKind::Boundary,
            stage: Stage::TICK,
            started_at: MonotonicTimestamp::new(1),
            finished_at: MonotonicTimestamp::new(2),
            operation_id: None,
            attempt_id: None,
            generation: 1,
            sequence: 1,
            game_day: 1,
            tick: 1,
            ledger_tick: 1,
            state_hash: StateHash::from_bytes([0x11; 32]),
        })
        .ok()?;
    let snapshot = recorder.snapshot().ok()?;
    encode_flight_snapshot(&snapshot).ok()
}

fn incident_seed() -> Option<Vec<u8>> {
    let identifier = |value: &str| SafeIdentifier::new(value).ok();
    let text = |value: &str| RedactedText::from_untrusted(value).ok();
    let environment = EnvironmentContext::new(
        GameContext {
            version: text("0.97a-RC11")?,
            locale: identifier("en_US")?,
        },
        ModContext {
            mod_id: identifier("sector_bourse")?,
            version: text("0.9.12-preview")?,
            build_id: identifier("fuzz-seed")?,
            load_order: 1,
        },
        BuildContext {
            core_version: text("sxb-core/0.1.0")?,
            build_id: identifier("fuzz-core")?,
            native_hash: Sha256Digest::from_bytes([0x11; 32]),
        },
        AbiContext {
            abi_version: 143,
            minimum_abi_version: 1,
        },
        SchemaContext {
            save_schema_version: 11,
            canonical_encoding_version: 2,
            state_schema_version: 2,
        },
        ProtocolContext {
            protocol_version: 1,
            fingerprint: Sha256Digest::from_bytes([0x22; 32]),
        },
    );
    let config = ConfigContext {
        config_schema_version: 1,
        scope_source: identifier("luna")?,
        developer_mode: false,
        runtime_policy_version: 1,
    };
    let ui = UiContext {
        surface: identifier("trading")?,
        view: identifier("fuzz")?,
        focused_control: None,
        last_hit_control: None,
    };
    let ring = RecentActionRing::new(2).ok()?;
    let mut ring = ring;
    ring.push(ActionRecord {
        sequence: 1,
        at_unix_millis: 1_700_000_000_000,
        boundary: ActionBoundary::UiInput,
        action: identifier("fuzz.action")?,
        phase: ActionPhase::Completed,
        operation_id: identifier("op-1")?,
        attempt_id: 1,
        outcome_code: Some(identifier("OK")?),
        summary: text("bounded fuzz action")?,
    })
    .ok()?;
    let failure = FailureSemantics::new(
        identifier("INC-FUZZ-0001")?,
        identifier("SXB-DIAG-FUZZ")?,
        identifier("sxb.error.diagnostic")?,
        FailureSeverity::Error,
        FailureRecoverability::ReadOnly,
        BusinessStateEffect::RolledBack,
        FailureOperation {
            operation_id: identifier("op-1")?,
            attempt_id: 1,
        },
        RetrySemantics {
            retryable: true,
            idempotent_replay: true,
            same_operation_id_required: true,
        },
        1_700_000_000_000,
        1_700_000_001_000,
        2,
        text("bounded fuzz incident")?,
    )
    .ok()?;
    IncidentPackage::new(environment, Some(config), Some(ui), ring, failure)
        .encode()
        .ok()
}
