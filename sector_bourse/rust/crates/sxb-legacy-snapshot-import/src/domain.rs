//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/domain.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   严格识别 MARKET（含 v5 sealed 根字段）、ACCOUNTS、COMPANIES、CORPORATE、HISTORY、JOURNAL 的旧外层版本与关键包装。
//!
//! 边界与不变量：
//!   不执行迁移或写状态；未支持的版本明确返回 UNSUPPORTED，已知版本缺少字段或哈希不闭合立即阻断。
//!
//! 已知风险：
//!   第一段核心只重算根、manifest、HISTORY、组合 JOURNAL 外层与紧凑信封哈希；深层业务哈希由后续领域 codec 接管。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use crate::diagnostics::ParserIssue;
use crate::encoding::{
    append_json_string, contains_control, decompress_stored, hash_text, is_generation_id,
    is_prefixed_sha256, is_raw_sha256, is_visible_ascii, raw_sha256_bytes, stored_codec_id,
    DecompressionFailure, SXBL1_CODEC_ID, SXBZ1_CODEC_ID,
};
use crate::json::{parse_document, parse_object, JsonObject, JsonValue};
use crate::model::{LegacyDomain, LegacyHistoryKind, LegacyIssueCode};
use std::collections::HashSet;
use sxb_application::{
    CompanyNewsArchiveEntryV1, CompanyNewsArchiveErrorV1, CompanyNewsArchiveSnapshotV1,
};
use sxb_canonical::CanonicalWriter;

const MARKET_EXPANDED_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "primary_instrument_id",
    "markets",
    "portfolio_hash",
];
const MARKET_LEGACY_SNAPSHOT_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state_hash",
    "impact_policy",
    "market_history",
    "journal_records",
    "state_hash",
];
const MARKET_SEALED_KEYS_CURRENT: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state",
    "retained_snapshot",
    "archived_records",
    "display_history",
    "removed_prefix_digest",
    "state_hash",
];
const MARKET_SEALED_KEYS_LEGACY: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state",
    "retained_snapshot",
    "archived_records",
    "removed_prefix_digest",
    "state_hash",
];
const MARKET_POLICY_KEYS: &[&str] = &[
    "pressure_retention_ppm",
    "pressure_per_turnover_bps",
    "player_pressure_cap_bps",
    "regime_pressure_target_bps",
    "math_algorithm_version",
    "policy_hash",
];
const COMPACT_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "payload_codec",
    "expanded_java_chars",
    "payload_java_chars",
    "expanded_sha256",
    "payload_sha256",
    "state_hash",
    "payload",
];
const COMPACT_MARKET_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "payload_codec",
    "expanded_java_chars",
    "payload_java_chars",
    "expanded_sha256",
    "payload_sha256",
    "portfolio_hash",
    "payload",
];
const ACCOUNTS_EXPANDED_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "runtime_identity",
    "reservation_policy",
    "positions",
    "orders",
    "ledger",
    "state_hash",
];
const ACCOUNTS_IDENTITY_KEYS: &[&str] = &[
    "runtime_id",
    "generation_id",
    "component_ids",
    "composition_hash",
];
const ACCOUNTS_POLICY_KEYS: &[&str] = &[
    "policy_id",
    "price_buffer_bps",
    "impact_buffer_bps",
    "fee_rate_bps",
    "minimum_fee_minor_units",
    "policy_hash",
];
const COMPANIES_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "environment_generation",
    "states",
    "events",
    "batches",
    "state_hash",
];
const CORPORATE_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "termination_events",
    "termination_store",
    "state_hash",
];
const TERMINATION_EVENT_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "events",
    "state_hash",
];
const TERMINATION_STORE_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "quotes",
    "price_records",
    "plans",
    "queues",
    "batches",
    "cashflows",
    "settlement_entries",
    "state_hash",
];
const PLACEHOLDER_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "domain",
    "state_hash",
];
const OPENING_JOURNAL_KEYS: &[&str] = &["schema", "opening_basis_id", "snapshot_hash", "intents"];
const OPENING_INTENT_KEYS: &[&str] = &[
    "intent_id",
    "frozen_evidence_hash",
    "intent_hash",
    "status",
    "request",
    "claim",
];
const OPENING_REQUEST_KEYS: &[&str] = &[
    "lineage_id",
    "opening_basis_id",
    "account_id",
    "amount_minor_units",
    "source_kind",
    "source_version",
    "source_evidence_hash",
    "policy_version",
    "game_day",
];
const OPENING_CLAIM_KEYS: &[&str] = &["status", "ledger_transaction_id"];
const WALLET_JOURNAL_KEYS: &[&str] = &["schema", "intents", "snapshot_hash"];
const WALLET_INTENT_KEYS: &[&str] = &[
    "wallet_intent_id",
    "account_id",
    "repayment_intent_id",
    "requested_wallet_debit_minor_units",
    "expected_wallet_delta_minor_units",
    "expected_deposit_minor_units",
    "observed_delta_minor_units",
    "action_id",
    "deposit_transaction_id",
    "repayment_transaction_id",
    "loan_repayment_transaction_id",
    "compensation_id",
    "pre_wallet_snapshot",
    "post_wallet_snapshot",
    "ledger_tick",
    "mode",
    "unfunded_mandatory_obligation_minor_units",
    "state",
    "ledger_rejection_code",
    "recovery_diagnostic_code",
];
const WALLET_SNAPSHOT_KEYS: &[&str] = &["account_id", "balance_minor_units"];
const BINDING_KEYS: &[&str] = &["legacy_company_id", "portable_company_id"];
const ARCHIVE_KEYS: &[&str] = &["entries", "state_hash"];
const ENTRY_KEYS: &[&str] = &[
    "company_id",
    "market_id",
    "game_day",
    "tick",
    "kind",
    "source_id",
    "source_hash",
    "signal_kind",
    "effective_pressure_delta_bps",
    "lifecycle_reason",
];
const LEDGER_KEYS: &[&str] = &[
    "last_game_day",
    "observation_hash",
    "facilities",
    "state_hash",
];
const FACILITY_KEYS: &[&str] = &[
    "facility_id",
    "monthly_income_minor_units",
    "remaining_disrupted_days_milli",
    "permanent_damage_minor_units",
    "restart_cost_minor_units",
    "functional",
    "disrupted",
];
const CAMPAIGN_CONFIG_KEYS: &[&str] = &[
    "schema_version",
    "ticks_per_day",
    "board_lot_size",
    "bootstrap_shares_outstanding_units",
    "bootstrap_fallback_price_raw",
    "multi_instrument_enabled",
    "maximum_instrument_count",
    "company_projection_policy_version",
    "eligible_roles",
    "eligible_kinds",
    "allow_player_owned",
    "allow_non_functional",
    "allow_building",
    "allow_upgrading",
    "company_projection_policy_hash",
    "valuation_policy_version",
    "minimum_market_cap_credits",
    "maximum_market_cap_credits",
    "valuation_policy_hash",
    "configuration_hash",
];

const HISTORY_PREFIXES: [&str; 6] = [
    "SXB-RUST-LIVE-V1",
    "SXB-RUST-LIVE-V2",
    "SXB-RUST-LIVE-V3",
    "SXB-RUST-LIVE-V4",
    "SXB-RUST-LIVE-V5",
    "SXB-RUST-LIVE-V6",
];
const STAGE1_HISTORY_KEYS: &[&str] = &[
    "schema",
    "committedWalletTransactions",
    "latestTick",
    "walletIntentId",
    "intentAccountId",
    "walletState",
    "requestedWalletDebitMinorUnits",
    "expectedWalletDeltaMinorUnits",
    "expectedDepositMinorUnits",
    "preWalletBalanceMinorUnits",
    "postWalletBalanceMinorUnits",
    "ledgerTick",
    "mode",
    "repaymentIntentId",
    "unfundedMandatoryObligationMinorUnits",
    "actionId",
    "depositTransactionId",
    "debtTransactionId",
    "loanTransactionId",
    "compensationId",
    "observedDepositMinorUnits",
];
const HISTORY_OWNER_KIND: &str = "RUST_AUTHORITY_LIVE_HISTORY_V1";
const HISTORY_OWNER_HASH_DOMAIN: &str = "SXB_RUST_AUTHORITY_HISTORY_OWNER_V1";
const HISTORY_OWNER_BASE_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "generation_id",
    "owner_kind",
    "live_runtime_payload",
    "live_runtime_payload_hash",
    "live_runtime_state_hash",
];

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub(crate) struct DomainFacts {
    pub accounts_generation_id: Option<String>,
    pub journal_opening_basis_id: Option<String>,
}

#[derive(Clone, Debug)]
pub(crate) struct DomainParseOutcome {
    pub version: Option<u32>,
    pub history_kind: Option<LegacyHistoryKind>,
    pub facts: DomainFacts,
    pub issues: Vec<ParserIssue>,
}

impl DomainParseOutcome {
    pub(crate) fn accepted(&self) -> bool {
        self.issues.is_empty()
    }
}

pub(crate) fn parse_domain(domain: LegacyDomain, source: &str, path: &str) -> DomainParseOutcome {
    let mut outcome = DomainParseOutcome {
        version: None,
        history_kind: None,
        facts: DomainFacts::default(),
        issues: Vec::new(),
    };
    let result = match domain {
        LegacyDomain::Market => parse_market(source, path, &mut outcome),
        LegacyDomain::Accounts => parse_accounts(source, path, &mut outcome),
        LegacyDomain::Companies => parse_companies(source, path, &mut outcome),
        LegacyDomain::Corporate => parse_corporate(source, path, &mut outcome),
        LegacyDomain::History => parse_history(source, path, &mut outcome),
        LegacyDomain::Journal => parse_journal(source, path, &mut outcome),
    };
    if let Err(issue) = result {
        outcome.issues.push(issue);
    }
    outcome
}

fn parse_market(
    source: &str,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    let object = parse_json_object(source, path)?;
    let schema = required_u32(&object, "schema_version", path)?;
    let encoding = required_u32(&object, "canonical_encoding_version", path)?;
    outcome.version = Some(encoding);
    if schema != 1 {
        return Err(unsupported(
            format!("{path}.schema_version"),
            format!("UNSUPPORTED MARKET schema version {schema}; current codec uses 1."),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillPortfolioSnapshotCodec.java:SCHEMA_VERSION",
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillSnapshotCodec.java:SCHEMA_VERSION",
            ],
        ));
    }
    if !(1..=5).contains(&encoding) {
        return Err(unsupported(
            format!("{path}.canonical_encoding_version"),
            format!(
                "UNSUPPORTED MARKET canonical_encoding_version {encoding}; current codec accepts 1..5."
            ),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillPortfolioSnapshotCodec.java:CANONICAL_ENCODING_VERSION_V1..V5",
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillSnapshotCodec.java:CANONICAL_ENCODING_VERSION_V1/V2/V4",
            ],
        ));
    }
    let compact = object.contains_key("payload");
    if compact {
        if !matches!(encoding, 3..=5) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::VersionMismatch,
                format!("{path}.payload"),
                "MARKET v1/v2 不接受紧凑 payload。",
            ));
        }
        return parse_compact_market(&object, encoding, path);
    }
    let portfolio_fields = object.contains_key("primary_instrument_id")
        || object.contains_key("markets")
        || object.contains_key("portfolio_hash");
    if !portfolio_fields {
        if !matches!(encoding, 1 | 2 | 4) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::VersionMismatch,
                format!("{path}.canonical_encoding_version"),
                format!("裸单市场 MARKET 不支持 canonical_encoding_version {encoding}。"),
            ));
        }
        return validate_legacy_market_snapshot(&object, encoding, path);
    }
    if encoding == 3 {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{path}.payload"),
            "MARKET v3 必须是带 payload 的紧凑信封。",
        ));
    }
    validate_expanded_market(&object, encoding, path)
}

fn parse_compact_market(
    object: &JsonObject,
    outer_version: u32,
    path: &str,
) -> Result<(), ParserIssue> {
    require_exact_keys(object, COMPACT_MARKET_KEYS, path)?;
    let schema = required_u32(object, "schema_version", path)?;
    if schema != 1 {
        return Err(schema_invalid(
            &format!("{path}.schema_version"),
            "紧凑 MARKET 信封 schema_version 必须为 1。",
        ));
    }
    let encoding = required_u32(object, "canonical_encoding_version", path)?;
    if encoding != outer_version {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::SchemaInvalid,
            format!("{path}.canonical_encoding_version"),
            "紧凑 MARKET 内层版本与活动版本不一致。",
        ));
    }
    let codec = required_string(object, "payload_codec", path)?;
    let payload = required_string(object, "payload", path)?;
    let expected_codec = stored_codec_id(&payload).ok_or_else(|| {
        ParserIssue::rejection(
            LegacyIssueCode::CompressionInvalid,
            format!("{path}.payload"),
            "紧凑 MARKET payload 缺少受支持的压缩前缀。",
        )
    })?;
    if codec != expected_codec {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::CompressionInvalid,
            format!("{path}.payload_codec"),
            "紧凑 MARKET payload_codec 与实际前缀不一致。",
        ));
    }
    validate_compact_hashes(object, &payload, path)?;
    if codec != SXBL1_CODEC_ID && codec != SXBZ1_CODEC_ID {
        return Err(unsupported(
            format!("{path}.payload_codec"),
            format!("UNSUPPORTED MARKET payload codec {codec}."),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/projection/PersistentTextCompressionV1.java:CODEC_ID",
                "src/main/java/org/sectorbourse/adapters/persistence/projection/PersistentTextCompressionV1.java:LEGACY_CODEC_ID",
            ],
        ));
    }
    let (expanded, decoded_codec) = decompress_stored(&payload)
        .map_err(|failure| compression_issue(&format!("{path}.payload"), failure))?;
    if decoded_codec != codec {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::CompressionInvalid,
            format!("{path}.payload_codec"),
            "紧凑 MARKET payload 实际前缀与 payload_codec 不一致。",
        ));
    }
    let expanded_chars = required_u64(object, "expanded_java_chars", path)?;
    if expanded_chars != utf16_len(&expanded)? {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DeclaredLengthMismatch,
            format!("{path}.expanded_java_chars"),
            "紧凑 MARKET 展开字符数与声明不一致。",
        ));
    }
    let expanded_hash = required_string(object, "expanded_sha256", path)?;
    if !is_prefixed_sha256(&expanded_hash) || expanded_hash != hash_text(&expanded) {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DomainHashMismatch,
            format!("{path}.expanded_sha256"),
            "紧凑 MARKET 展开内容哈希与声明不一致。",
        ));
    }
    let expected_expanded = match outer_version {
        3 => 2,
        4 => 4,
        5 => 5,
        _ => {
            return Err(unsupported(
                format!("{path}.canonical_encoding_version"),
                format!("UNSUPPORTED compact MARKET version {outer_version}."),
                &[
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillPortfolioSnapshotCodec.java:CANONICAL_ENCODING_VERSION_V3..V5",
                ],
            ));
        }
    };
    let expanded_object = parse_json_object(&expanded, &format!("{path}.payload.expanded"))?;
    let expanded_version = required_u32(
        &expanded_object,
        "canonical_encoding_version",
        &format!("{path}.payload.expanded"),
    )?;
    if expanded_version != expected_expanded {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{path}.payload.expanded.canonical_encoding_version"),
            format!("紧凑 MARKET 展开版本 {expanded_version} 与期望 {expected_expanded} 不一致。"),
        ));
    }
    validate_expanded_market(
        &expanded_object,
        expected_expanded,
        &format!("{path}.payload.expanded"),
    )?;
    let outer_hash = required_string(object, "portfolio_hash", path)?;
    let inner_hash = required_string(
        &expanded_object,
        "portfolio_hash",
        &format!("{path}.payload.expanded"),
    )?;
    if outer_hash != inner_hash {
        return Err(ParserIssue::conflict(
            LegacyIssueCode::DomainHashMismatch,
            format!("{path}.portfolio_hash"),
            "紧凑 MARKET 外层 portfolio_hash 与展开内容不一致。",
        ));
    }
    Ok(())
}

fn validate_legacy_market_snapshot(
    object: &JsonObject,
    encoding: u32,
    path: &str,
) -> Result<(), ParserIssue> {
    require_exact_keys(object, MARKET_LEGACY_SNAPSHOT_KEYS, path)?;
    let schema = required_u32(object, "schema_version", path)?;
    let observed_encoding = required_u32(object, "canonical_encoding_version", path)?;
    if schema != 1 || observed_encoding != encoding {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{path}.canonical_encoding_version"),
            "裸单市场 MARKET 的 schema 或 canonical_encoding_version 与已识别版本不一致。",
        ));
    }
    let initial_hash = required_string(object, "initial_market_state_hash", path)?;
    require_raw_hash_value(&initial_hash, &format!("{path}.initial_market_state_hash"))?;
    let policy = required_object_value(object, "impact_policy", path)?;
    require_exact_keys(policy, MARKET_POLICY_KEYS, &format!("{path}.impact_policy"))?;
    for field in [
        "pressure_retention_ppm",
        "pressure_per_turnover_bps",
        "player_pressure_cap_bps",
        "regime_pressure_target_bps",
    ] {
        let _ = required_i64(policy, field, &format!("{path}.impact_policy"))?;
    }
    let _ = required_identifier(
        policy,
        "math_algorithm_version",
        &format!("{path}.impact_policy"),
    )?;
    require_raw_hash_field(policy, "policy_hash", &format!("{path}.impact_policy"))?;
    let history = required_array(object, "market_history", path)?;
    if history.is_empty() {
        return Err(schema_invalid(
            &format!("{path}.market_history"),
            "裸单市场 MARKET 的 market_history 不得为空。",
        ));
    }
    for (index, row) in history.iter().enumerate() {
        if row.as_object().is_none() {
            return Err(schema_invalid(
                &format!("{path}.market_history[{index}]"),
                "market_history 行必须是对象。",
            ));
        }
    }
    let _ = required_array(object, "journal_records", path)?;
    require_raw_hash_field(object, "state_hash", path).map(|_| ())
}

fn validate_expanded_market(
    object: &JsonObject,
    expected_version: u32,
    path: &str,
) -> Result<(), ParserIssue> {
    require_exact_keys(object, MARKET_EXPANDED_KEYS, path)?;
    let schema = required_u32(object, "schema_version", path)?;
    let encoding = required_u32(object, "canonical_encoding_version", path)?;
    if schema != 1 || encoding != expected_version {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{path}.canonical_encoding_version"),
            format!(
                "MARKET 展开信封版本不匹配：schema={schema}, encoding={encoding}, expected={expected_version}。"
            ),
        ));
    }
    let _primary = required_identifier(object, "primary_instrument_id", path)?;
    let portfolio_hash = required_string(object, "portfolio_hash", path)?;
    if !is_raw_sha256(&portfolio_hash) {
        return Err(schema_invalid(
            &format!("{path}.portfolio_hash"),
            "portfolio_hash 必须是 64 位小写十六进制。",
        ));
    }
    let markets = required_array(object, "markets", path)?;
    if markets.is_empty() {
        return Err(schema_invalid(
            &format!("{path}.markets"),
            "MARKET markets 不得为空。",
        ));
    }
    let mut instruments = HashSet::new();
    for (index, value) in markets.iter().enumerate() {
        let item_path = format!("{path}.markets[{index}]");
        let market = value
            .as_object()
            .ok_or_else(|| schema_invalid(&item_path, "market 行必须是对象。"))?;
        let expected_fills_key = if encoding == 5 {
            "sealed_fills"
        } else {
            "fills"
        };
        let expected_keys = ["instrument_id", expected_fills_key];
        require_exact_keys(market, &expected_keys, &item_path)?;
        let instrument_id = required_identifier(market, "instrument_id", &item_path)?;
        if !instruments.insert(instrument_id.clone()) {
            return Err(ParserIssue::conflict(
                LegacyIssueCode::DuplicateDomain,
                format!("{item_path}.instrument_id"),
                format!("MARKET 包含重复 instrument_id {instrument_id}。"),
            ));
        }
        let fills = required_object_value(market, expected_fills_key, &item_path)?;
        let inner_schema = required_u32(
            fills,
            "schema_version",
            &format!("{item_path}.{expected_fills_key}"),
        )?;
        let inner_encoding = required_u32(
            fills,
            "canonical_encoding_version",
            &format!("{item_path}.{expected_fills_key}"),
        )?;
        if encoding == 5 {
            if !(1..=2).contains(&inner_schema) {
                return Err(unsupported(
                    format!("{item_path}.{expected_fills_key}.schema_version"),
                    format!("UNSUPPORTED MARKET sealed fills schema version {inner_schema}."),
                    &[
                        "src/main/java/org/sectorbourse/contracts/runtime/RuntimeFillSealedSnapshotV1.java:LEGACY_SCHEMA_VERSION",
                        "src/main/java/org/sectorbourse/contracts/runtime/RuntimeFillSealedSnapshotV1.java:SCHEMA_VERSION",
                    ],
                ));
            }
            if inner_encoding != 2 {
                return Err(ParserIssue::rejection(
                    LegacyIssueCode::VersionMismatch,
                    format!("{item_path}.{expected_fills_key}.canonical_encoding_version"),
                    "MARKET v5 sealed_fills 必须使用 canonical_encoding_version 2。",
                ));
            }
            validate_sealed_market_snapshot(
                fills,
                inner_schema,
                &format!("{item_path}.{expected_fills_key}"),
            )?;
        } else if inner_schema != 1 {
            return Err(unsupported(
                format!("{item_path}.{expected_fills_key}.schema_version"),
                format!("UNSUPPORTED MARKET fills schema version {inner_schema}."),
                &[
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillSnapshotCodec.java:SCHEMA_VERSION",
                ],
            ));
        } else {
            let expected_inner_encoding = match encoding {
                1 => 1,
                2 => 2,
                4 => 4,
                _ => {
                    return Err(ParserIssue::rejection(
                        LegacyIssueCode::VersionMismatch,
                        format!("{path}.canonical_encoding_version"),
                        format!("MARKET portfolio 版本 {encoding} 不能直接承载 fills 子快照。"),
                    ));
                }
            };
            if inner_encoding != expected_inner_encoding {
                return Err(ParserIssue::rejection(
                    LegacyIssueCode::VersionMismatch,
                    format!("{item_path}.{expected_fills_key}.canonical_encoding_version"),
                    format!(
                        "MARKET portfolio v{encoding} 的 fills 版本 {inner_encoding} 与期望 {expected_inner_encoding} 不一致。"
                    ),
                ));
            }
        }
        require_raw_hash_field(
            fills,
            "state_hash",
            &format!("{item_path}.{expected_fills_key}"),
        )?;
    }
    Ok(())
}

fn validate_sealed_market_snapshot(
    object: &JsonObject,
    schema_version: u32,
    path: &str,
) -> Result<(), ParserIssue> {
    let expected_keys = if schema_version == 1 {
        MARKET_SEALED_KEYS_LEGACY
    } else {
        MARKET_SEALED_KEYS_CURRENT
    };
    require_exact_keys(object, expected_keys, path)?;
    let _ = required_object_value(object, "initial_market_state", path)?;
    let retained = required_object_value(object, "retained_snapshot", path)?;
    let _ = required_object_value(object, "archived_records", path)?;
    if schema_version == 2 {
        let _ = required_array(object, "display_history", path)?;
    }
    let removed_prefix_digest = required_string(object, "removed_prefix_digest", path)?;
    if !is_raw_sha256(&removed_prefix_digest) {
        return Err(schema_invalid(
            &format!("{path}.removed_prefix_digest"),
            "removed_prefix_digest 必须是 64 位小写十六进制。",
        ));
    }
    let retained_path = format!("{path}.retained_snapshot");
    let retained_schema = required_u32(retained, "schema_version", &retained_path)?;
    if retained_schema != 1 {
        return Err(unsupported(
            format!("{retained_path}.schema_version"),
            format!("UNSUPPORTED retained fill snapshot schema version {retained_schema}."),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillSnapshotCodec.java:SCHEMA_VERSION",
            ],
        ));
    }
    let retained_encoding = required_u32(retained, "canonical_encoding_version", &retained_path)?;
    if retained_encoding != 2 {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{retained_path}.canonical_encoding_version"),
            "retained_snapshot 必须使用 canonical_encoding_version 2 的账本引用形态。",
        ));
    }
    Ok(())
}

fn parse_accounts(
    source: &str,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    let object = parse_json_object(source, path)?;
    let schema = required_u32(&object, "schema_version", path)?;
    let encoding = required_u32(&object, "canonical_encoding_version", path)?;
    outcome.version = Some(encoding);
    if schema != 1 {
        return Err(unsupported(
            format!("{path}.schema_version"),
            format!("UNSUPPORTED ACCOUNTS schema version {schema}."),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeAccountsPartCodec.java:SCHEMA_VERSION",
            ],
        ));
    }
    if !(1..=3).contains(&encoding) {
        return Err(unsupported(
            format!("{path}.canonical_encoding_version"),
            format!(
                "UNSUPPORTED ACCOUNTS canonical_encoding_version {encoding}; current codec accepts 1..3."
            ),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeAccountsPartCodec.java:CANONICAL_ENCODING_VERSION_V1..V3",
            ],
        ));
    }
    if encoding == 3 {
        parse_compact_accounts(&object, path, outcome)
    } else {
        validate_expanded_accounts(&object, encoding, path, outcome)
    }
}

fn parse_compact_accounts(
    object: &JsonObject,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    require_exact_keys(object, COMPACT_KEYS, path)?;
    let schema = required_u32(object, "schema_version", path)?;
    if schema != 1 {
        return Err(schema_invalid(
            &format!("{path}.schema_version"),
            "紧凑 ACCOUNTS schema_version 必须为 1。",
        ));
    }
    let codec = required_string(object, "payload_codec", path)?;
    let payload = required_string(object, "payload", path)?;
    let expected_codec = stored_codec_id(&payload).ok_or_else(|| {
        ParserIssue::rejection(
            LegacyIssueCode::CompressionInvalid,
            format!("{path}.payload"),
            "紧凑 ACCOUNTS payload 缺少受支持的压缩前缀。",
        )
    })?;
    if codec != expected_codec {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::CompressionInvalid,
            format!("{path}.payload_codec"),
            "紧凑 ACCOUNTS payload_codec 与实际前缀不一致。",
        ));
    }
    validate_compact_hashes(object, &payload, path)?;
    let (expanded, decoded_codec) = decompress_stored(&payload)
        .map_err(|failure| compression_issue(&format!("{path}.payload"), failure))?;
    if decoded_codec != codec {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::CompressionInvalid,
            format!("{path}.payload_codec"),
            "紧凑 ACCOUNTS payload 实际前缀与 payload_codec 不一致。",
        ));
    }
    if required_u64(object, "expanded_java_chars", path)? != utf16_len(&expanded)? {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DeclaredLengthMismatch,
            format!("{path}.expanded_java_chars"),
            "紧凑 ACCOUNTS 展开字符数与声明不一致。",
        ));
    }
    let expanded_hash = required_string(object, "expanded_sha256", path)?;
    if !is_prefixed_sha256(&expanded_hash) || expanded_hash != hash_text(&expanded) {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DomainHashMismatch,
            format!("{path}.expanded_sha256"),
            "紧凑 ACCOUNTS 展开内容哈希与声明不一致。",
        ));
    }
    let expanded_object = parse_json_object(&expanded, &format!("{path}.payload.expanded"))?;
    let expanded_version = required_u32(
        &expanded_object,
        "canonical_encoding_version",
        &format!("{path}.payload.expanded"),
    )?;
    if expanded_version != 2 {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{path}.payload.expanded.canonical_encoding_version"),
            "紧凑 ACCOUNTS 展开内容必须为 canonical_encoding_version 2。",
        ));
    }
    validate_expanded_accounts(
        &expanded_object,
        2,
        &format!("{path}.payload.expanded"),
        outcome,
    )?;
    let state_hash = required_string(object, "state_hash", path)?;
    let inner_hash = required_string(
        &expanded_object,
        "state_hash",
        &format!("{path}.payload.expanded"),
    )?;
    if state_hash != inner_hash {
        return Err(ParserIssue::conflict(
            LegacyIssueCode::DomainHashMismatch,
            format!("{path}.state_hash"),
            "紧凑 ACCOUNTS 外层 state_hash 与展开内容不一致。",
        ));
    }
    Ok(())
}

fn validate_expanded_accounts(
    object: &JsonObject,
    expected_version: u32,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    require_exact_keys(object, ACCOUNTS_EXPANDED_KEYS, path)?;
    let schema = required_u32(object, "schema_version", path)?;
    let encoding = required_u32(object, "canonical_encoding_version", path)?;
    if schema != 1 || encoding != expected_version {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::SchemaInvalid,
            format!("{path}.canonical_encoding_version"),
            format!(
                "ACCOUNTS 展开信封版本不匹配：schema={schema}, encoding={encoding}, expected={expected_version}。"
            ),
        ));
    }
    let identity = required_object_value(object, "runtime_identity", path)?;
    require_exact_keys(
        identity,
        ACCOUNTS_IDENTITY_KEYS,
        &format!("{path}.runtime_identity"),
    )?;
    let _runtime_id =
        required_identifier(identity, "runtime_id", &format!("{path}.runtime_identity"))?;
    let generation_id = required_string(
        identity,
        "generation_id",
        &format!("{path}.runtime_identity"),
    )?;
    if !is_generation_id(&generation_id) {
        return Err(schema_invalid(
            &format!("{path}.runtime_identity.generation_id"),
            "ACCOUNTS generation_id 必须是恰好 10 位数字。",
        ));
    }
    let components = required_array(
        identity,
        "component_ids",
        &format!("{path}.runtime_identity"),
    )?;
    let mut component_ids = HashSet::new();
    for (index, value) in components.iter().enumerate() {
        let text = value.as_str().ok_or_else(|| {
            schema_invalid(
                &format!("{path}.runtime_identity.component_ids[{index}]"),
                "component_id 必须是字符串。",
            )
        })?;
        validate_identifier_value(
            &format!("{path}.runtime_identity.component_ids[{index}]"),
            text,
        )?;
        if !component_ids.insert(text.to_owned()) {
            return Err(ParserIssue::conflict(
                LegacyIssueCode::DuplicateDomain,
                format!("{path}.runtime_identity.component_ids[{index}]"),
                "ACCOUNTS component_ids 包含重复身份。",
            ));
        }
    }
    let composition_hash = required_string(
        identity,
        "composition_hash",
        &format!("{path}.runtime_identity"),
    )?;
    validate_identifier_value(
        &format!("{path}.runtime_identity.composition_hash"),
        &composition_hash,
    )?;
    let policy = required_object_value(object, "reservation_policy", path)?;
    require_exact_keys(
        policy,
        ACCOUNTS_POLICY_KEYS,
        &format!("{path}.reservation_policy"),
    )?;
    validate_identifier_value(
        &format!("{path}.reservation_policy.policy_id"),
        &required_string(policy, "policy_id", &format!("{path}.reservation_policy"))?,
    )?;
    for field in [
        "price_buffer_bps",
        "impact_buffer_bps",
        "fee_rate_bps",
        "minimum_fee_minor_units",
    ] {
        let _ = required_i64(policy, field, &format!("{path}.reservation_policy"))?;
    }
    validate_identifier_value(
        &format!("{path}.reservation_policy.policy_hash"),
        &required_string(policy, "policy_hash", &format!("{path}.reservation_policy"))?,
    )?;
    for field in ["positions", "orders", "ledger"] {
        let nested = required_object_value(object, field, path)?;
        let nested_schema = required_u32(nested, "schema_version", &format!("{path}.{field}"))?;
        if nested_schema != 1 {
            return Err(unsupported(
                format!("{path}.{field}.schema_version"),
                format!("UNSUPPORTED ACCOUNTS {field} schema version {nested_schema}."),
                &[
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimePositionSnapshotCodec.java:SCHEMA_VERSION",
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeOrderSnapshotCodec.java:SCHEMA_VERSION",
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeLedgerSnapshotCodec.java:SCHEMA_VERSION",
                ],
            ));
        }
    }
    let state_hash = required_string(object, "state_hash", path)?;
    if !is_prefixed_sha256(&state_hash) {
        return Err(schema_invalid(
            &format!("{path}.state_hash"),
            "ACCOUNTS state_hash 必须是 sha256: 加 64 位小写十六进制。",
        ));
    }
    outcome.facts.accounts_generation_id = Some(generation_id);
    Ok(())
}

fn parse_companies(
    source: &str,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    let object = parse_json_object(source, path)?;
    let schema = required_u32(&object, "schema_version", path)?;
    let encoding = required_u32(&object, "canonical_encoding_version", path)?;
    outcome.version = Some(schema);
    if schema != 1 || encoding != 1 {
        return Err(unsupported(
            format!("{path}.schema_version"),
            format!(
                "UNSUPPORTED COMPANIES versions schema={schema}, canonical_encoding_version={encoding}; current codec uses 1/1."
            ),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/CompanyLifecycleSnapshotCodec.java:SCHEMA_VERSION",
                "src/main/java/org/sectorbourse/adapters/persistence/memory/CompanyLifecycleSnapshotCodec.java:CANONICAL_ENCODING_VERSION",
            ],
        ));
    }
    require_exact_keys(&object, COMPANIES_KEYS, path)?;
    let environment_generation = required_i64(&object, "environment_generation", path)?;
    if environment_generation < 0 {
        return Err(schema_invalid(
            &format!("{path}.environment_generation"),
            "environment_generation 不得为负。",
        ));
    }
    for field in ["states", "events", "batches"] {
        let _ = required_array(&object, field, path)?;
    }
    let state_hash = required_string(&object, "state_hash", path)?;
    if !is_raw_sha256(&state_hash) {
        return Err(schema_invalid(
            &format!("{path}.state_hash"),
            "COMPANIES state_hash 必须是 64 位小写十六进制。",
        ));
    }
    Ok(())
}

fn parse_corporate(
    source: &str,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    let object = parse_json_object(source, path)?;
    let schema = required_u32(&object, "schema_version", path)?;
    outcome.version = Some(schema);
    if schema != 1 {
        return Err(unsupported(
            format!("{path}.schema_version"),
            format!("UNSUPPORTED CORPORATE schema version {schema}."),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/TerminationCorporatePartCodec.java:SCHEMA_VERSION",
            ],
        ));
    }
    if object.contains_key("termination_events") {
        require_exact_keys(&object, CORPORATE_KEYS, path)?;
        if required_u32(&object, "canonical_encoding_version", path)? != 1 {
            return Err(unsupported(
                format!("{path}.canonical_encoding_version"),
                "UNSUPPORTED CORPORATE canonical_encoding_version; current codec uses 1.",
                &[
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/TerminationCorporatePartCodec.java:CANONICAL_ENCODING_VERSION",
                ],
            ));
        }
        let events_text = required_string(&object, "termination_events", path)?;
        let events = parse_json_object(&events_text, &format!("{path}.termination_events"))?;
        validate_termination_events(&events, &format!("{path}.termination_events"))?;
        let events_hash =
            require_raw_hash_field(&events, "state_hash", &format!("{path}.termination_events"))?;
        let store_text = required_string(&object, "termination_store", path)?;
        let store = parse_json_object(&store_text, &format!("{path}.termination_store"))?;
        require_exact_keys(
            &store,
            TERMINATION_STORE_KEYS,
            &format!("{path}.termination_store"),
        )?;
        if required_u32(
            &store,
            "schema_version",
            &format!("{path}.termination_store"),
        )? != 1
            || required_u32(
                &store,
                "canonical_encoding_version",
                &format!("{path}.termination_store"),
            )? != 1
        {
            return Err(unsupported(
                format!("{path}.termination_store"),
                "UNSUPPORTED termination store schema; current codec uses 1/1.",
                &[
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/TerminationStoreSnapshotCodec.java:SCHEMA_VERSION",
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/TerminationStoreSnapshotCodec.java:CANONICAL_ENCODING_VERSION",
                ],
            ));
        }
        for field in [
            "quotes",
            "price_records",
            "plans",
            "queues",
            "batches",
            "cashflows",
            "settlement_entries",
        ] {
            let _ = required_array(&store, field, &format!("{path}.termination_store"))?;
        }
        let store_hash =
            require_raw_hash_field(&store, "state_hash", &format!("{path}.termination_store"))?;
        let expected_hash = compute_termination_corporate_hash(&events_hash, &store_hash)?;
        let stored_hash = require_raw_hash_field(&object, "state_hash", path)?;
        if stored_hash != expected_hash {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::DomainHashMismatch,
                format!("{path}.state_hash"),
                "CORPORATE state_hash 与终止事件和存储状态哈希重算结果不一致。",
            ));
        }
        Ok(())
    } else {
        require_exact_keys(&object, TERMINATION_EVENT_KEYS, path)?;
        validate_termination_events(&object, path)?;
        Err(ParserIssue::missing(
            LegacyIssueCode::LegacyImplicitEmpty,
            format!("{path}.termination_store"),
            "旧 CORPORATE 只含 termination_events；不能以隐式空 termination_store 替代缺失源证据，本切片不自动放行。",
        ))
    }
}

fn validate_termination_events(object: &JsonObject, path: &str) -> Result<(), ParserIssue> {
    require_exact_keys(object, TERMINATION_EVENT_KEYS, path)?;
    if required_u32(object, "canonical_encoding_version", path)? != 1 {
        return Err(unsupported(
            format!("{path}.canonical_encoding_version"),
            "UNSUPPORTED termination events canonical_encoding_version; current codec uses 1.",
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/TerminationEventSnapshotCodec.java:CANONICAL_ENCODING_VERSION",
            ],
        ));
    }
    let _ = required_array(object, "events", path)?;
    require_raw_hash_field(object, "state_hash", path).map(|_| ())
}

fn parse_history(
    source: &str,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    if source.starts_with("SXB-RUST-LIVE-") {
        return parse_history_wrapper(source, path, outcome);
    }
    if source
        .trim_start_matches([' ', '\t', '\r', '\n'])
        .starts_with('{')
    {
        let object = parse_json_object(source, path)?;
        if let Some(schema) = object.get("schema").and_then(JsonValue::as_str) {
            if schema.starts_with("stage1.history.") {
                outcome.version = schema
                    .strip_prefix("stage1.history.v")
                    .and_then(|value| value.parse::<u32>().ok());
                if schema == "stage1.history.v1" {
                    return parse_stage1_history_v1(source, &object, path, outcome);
                }
                return Err(unsupported(
                    format!("{path}.schema"),
                    format!("UNSUPPORTED {schema}；当前 generation_assembly 只定义 stage1.history.v1。"),
                    &[
                        "rust/crates/sxb-application/src/generation_assembly.rs:LEGACY_HISTORY_SCHEMA",
                        "rust/crates/sxb-application/src/generation_assembly.rs:validate_legacy_history",
                    ],
                ));
            }
        }
        if object.contains_key("owner_kind") {
            return parse_history_owner(source, &object, path, outcome);
        }
        return parse_history_placeholder(&object, path, outcome);
    }
    Err(schema_invalid(
        path,
        "HISTORY 既不是已支持的 SXB-RUST-LIVE-V1..V6，也不是显式占位符或已知旧 schema。",
    ))
}

fn parse_stage1_history_v1(
    source: &str,
    object: &JsonObject,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    require_exact_ordered_keys(object, STAGE1_HISTORY_KEYS, path)?;
    let mut values = Vec::with_capacity(STAGE1_HISTORY_KEYS.len());
    for key in STAGE1_HISTORY_KEYS {
        values.push(required_string(object, key, path)?);
    }
    if values[0] != "stage1.history.v1" {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{path}.schema"),
            "stage1 HISTORY schema 与已知 v1 不一致。",
        ));
    }
    parse_java_i32_nonnegative(&values[1], &format!("{path}.committedWalletTransactions"))?;
    if values[2] != "none" {
        parse_java_i64_nonnegative(&values[2], &format!("{path}.latestTick"))?;
    }
    validate_stage1_identifier(&values[3], &format!("{path}.walletIntentId"))?;
    validate_stage1_identifier(&values[4], &format!("{path}.intentAccountId"))?;
    if !matches!(
        values[5].as_str(),
        "PREPARED"
            | "WITHDRAWAL_DEBITED"
            | "WALLET_APPLIED"
            | "DEPOSIT_COMMITTED"
            | "WITHDRAWAL_COMMITTED"
            | "REPAYMENT_COMMITTED"
            | "COMPLETED"
            | "PARTIALLY_APPLIED"
            | "FAILED_NO_SIDE_EFFECT"
            | "RECOVERY_REQUIRED"
    ) {
        return Err(schema_invalid(
            &format!("{path}.walletState"),
            "stage1 HISTORY walletState 不是已知 SagaState。",
        ));
    }
    for (index, key) in [6usize, 7, 8, 9, 10, 11, 14].into_iter().enumerate() {
        let _ = index;
        parse_java_i64(
            &values[key],
            &format!("{path}.{}", STAGE1_HISTORY_KEYS[key]),
        )?;
    }
    if !matches!(
        values[12].as_str(),
        "DEPOSIT" | "WITHDRAW" | "REPAY_LIABILITIES"
    ) {
        return Err(schema_invalid(
            &format!("{path}.mode"),
            "stage1 HISTORY mode 不是已知 WalletSagaMode。",
        ));
    }
    for key in [13usize, 15, 16, 17, 18, 19] {
        if values[key] != "none" {
            validate_stage1_identifier(
                &values[key],
                &format!("{path}.{}", STAGE1_HISTORY_KEYS[key]),
            )?;
        }
    }
    if values[20] != "none" {
        parse_java_i64(&values[20], &format!("{path}.{}", STAGE1_HISTORY_KEYS[20]))?;
    }
    let mut canonical = String::from("{");
    for (index, (key, value)) in STAGE1_HISTORY_KEYS.iter().zip(values.iter()).enumerate() {
        if index > 0 {
            canonical.push(',');
        }
        append_json_string(&mut canonical, key);
        canonical.push(':');
        append_json_string(&mut canonical, value);
    }
    canonical.push('}');
    if canonical != source {
        return Err(schema_invalid(path, "stage1 HISTORY 不是精确规范 JSON。"));
    }
    outcome.version = Some(1);
    outcome.history_kind = Some(LegacyHistoryKind::Stage1Evidence);
    Ok(())
}

fn parse_history_owner(
    _source: &str,
    object: &JsonObject,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    let schema = required_u32(object, "schema_version", path)?;
    let encoding = required_u32(object, "canonical_encoding_version", path)?;
    outcome.version = Some(schema);
    if !(1..=6).contains(&schema) {
        return Err(unsupported(
            format!("{path}.schema_version"),
            format!("UNSUPPORTED Rust HISTORY owner schema version {schema}."),
            &[
                "rust/crates/sxb-application/src/rust_authority_history_owner.rs:SCHEMA_VERSION_V1..V6",
            ],
        ));
    }
    if encoding != schema {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::VersionMismatch,
            format!("{path}.canonical_encoding_version"),
            format!("Rust HISTORY owner encoding {encoding} 与 schema {schema} 不一致。"),
        ));
    }
    let owner_kind = required_string(object, "owner_kind", path)?;
    if owner_kind != HISTORY_OWNER_KIND {
        return Err(schema_invalid(
            &format!("{path}.owner_kind"),
            "HISTORY owner_kind 不是 RUST_AUTHORITY_LIVE_HISTORY_V1。",
        ));
    }
    validate_history_owner_keys_and_order(object, schema, path)?;
    let generation_id = required_string(object, "generation_id", path)?;
    if !is_generation_id(&generation_id) {
        return Err(schema_invalid(
            &format!("{path}.generation_id"),
            "HISTORY owner generation_id 必须是 10 位数字。",
        ));
    }
    let live_payload = required_string(object, "live_runtime_payload", path)?;
    let live_hash = require_raw_hash_field(object, "live_runtime_payload_hash", path)?;
    let live_state_hash = require_raw_hash_field(object, "live_runtime_state_hash", path)?;
    if live_hash != raw_sha256_bytes(live_payload.as_bytes()) {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::HistoryHashMismatch,
            format!("{path}.live_runtime_payload_hash"),
            "HISTORY owner live_runtime_payload_hash 与载荷不一致。",
        ));
    }
    let live_object = parse_json_object(&live_payload, &format!("{path}.live_runtime_payload"))?;
    let payload_state_hash = required_string(
        &live_object,
        "state_hash",
        &format!("{path}.live_runtime_payload"),
    )?;
    if payload_state_hash != live_state_hash {
        return Err(ParserIssue::conflict(
            LegacyIssueCode::HistoryHashMismatch,
            format!("{path}.live_runtime_state_hash"),
            "HISTORY owner live_runtime_state_hash 与内嵌载荷 state_hash 冲突。",
        ));
    }
    let mut present = [false; 5];
    for (index, (prefix, value_prefix)) in [
        ("product_catalog_payload", "productCatalog"),
        ("product_quote_payload", "productQuotes"),
        ("fund_book_payload", "fundBook"),
        ("fund_runtime_payload", "fundRuntime"),
        ("dividend_runtime_payload", "dividendRuntime"),
    ]
    .iter()
    .enumerate()
    {
        let hash_key = prefix.replace("payload", "payload_hash");
        let payload_value = object.get(prefix);
        let hash_value = object.get(&hash_key);
        match (payload_value, hash_value) {
            (None, None) => {}
            (Some(payload), Some(hash)) => {
                let payload = payload.as_str().ok_or_else(|| {
                    schema_invalid(
                        &format!("{path}.{prefix}"),
                        "HISTORY owner 子载荷必须是字符串。",
                    )
                })?;
                let hash = hash.as_str().ok_or_else(|| {
                    schema_invalid(
                        &format!("{path}.{hash_key}"),
                        "HISTORY owner 子哈希必须是字符串。",
                    )
                })?;
                if !is_raw_sha256(hash) || hash != raw_sha256_bytes(payload.as_bytes()) {
                    return Err(ParserIssue::rejection(
                        LegacyIssueCode::HistoryHashMismatch,
                        format!("{path}.{hash_key}"),
                        format!("HISTORY owner {value_prefix} 子载荷哈希不一致。"),
                    ));
                }
                let _ = parse_json_document(payload, &format!("{path}.{prefix}"))?;
                present[index] = true;
            }
            _ => {
                return Err(ParserIssue::missing(
                    LegacyIssueCode::MissingField,
                    format!("{path}.{prefix}"),
                    "HISTORY owner 子载荷与哈希必须同时存在或同时缺省。",
                ));
            }
        }
    }
    validate_history_owner_slots(schema, present, path)?;
    let legacy_present = match (
        object.get("legacy_history_payload"),
        object.get("legacy_history_payload_hash"),
    ) {
        (Some(JsonValue::Null), Some(JsonValue::Null)) => false,
        (Some(JsonValue::String(payload)), Some(JsonValue::String(hash))) => {
            if !is_raw_sha256(hash) || *hash != raw_sha256_bytes(payload.as_bytes()) {
                return Err(ParserIssue::rejection(
                    LegacyIssueCode::HistoryHashMismatch,
                    format!("{path}.legacy_history_payload_hash"),
                    "HISTORY owner legacy_history_payload_hash 与载荷不一致。",
                ));
            }
            let legacy_object =
                parse_json_object(payload, &format!("{path}.legacy_history_payload"))?;
            let mut legacy_outcome = DomainParseOutcome {
                version: None,
                history_kind: None,
                facts: DomainFacts::default(),
                issues: Vec::new(),
            };
            parse_stage1_history_v1(
                payload,
                &legacy_object,
                &format!("{path}.legacy_history_payload"),
                &mut legacy_outcome,
            )?;
            true
        }
        _ => {
            return Err(ParserIssue::missing(
                LegacyIssueCode::MissingField,
                format!("{path}.legacy_history_payload"),
                "legacy_history_payload 与哈希必须同为 null 或同时为字符串。",
            ));
        }
    };
    let stored_owner_hash = require_raw_hash_field(object, "owner_hash", path)?;
    let computed_owner_hash = compute_history_owner_hash(
        schema,
        encoding,
        &generation_id,
        &live_hash,
        &live_state_hash,
        &present,
        legacy_present,
        object,
        path,
    )?;
    if stored_owner_hash != computed_owner_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::HistoryHashMismatch,
            format!("{path}.owner_hash"),
            "HISTORY owner_hash 与规范字段重算结果不一致。",
        ));
    }
    outcome.history_kind = Some(LegacyHistoryKind::RustAuthorityOwner);
    Ok(())
}

fn validate_history_owner_keys_and_order(
    object: &JsonObject,
    schema: u32,
    path: &str,
) -> Result<(), ParserIssue> {
    let groups = [
        ("product_catalog_payload", "product_catalog_payload_hash"),
        ("product_quote_payload", "product_quote_payload_hash"),
        ("fund_book_payload", "fund_book_payload_hash"),
        ("fund_runtime_payload", "fund_runtime_payload_hash"),
        ("dividend_runtime_payload", "dividend_runtime_payload_hash"),
    ];
    let mut expected: Vec<&str> = HISTORY_OWNER_BASE_KEYS.to_vec();
    for (payload, hash) in groups {
        let has_payload = object.contains_key(payload);
        let has_hash = object.contains_key(hash);
        if has_payload != has_hash {
            return Err(ParserIssue::missing(
                LegacyIssueCode::MissingField,
                format!("{path}.{payload}"),
                "HISTORY owner 子载荷与哈希必须同时存在或同时缺省。",
            ));
        }
        if has_payload {
            expected.push(payload);
            expected.push(hash);
        }
    }
    expected.extend([
        "legacy_history_payload",
        "legacy_history_payload_hash",
        "owner_hash",
    ]);
    for (key, _) in object.iter() {
        if !expected.contains(&key) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::SchemaInvalid,
                format!("{path}.{key}"),
                format!("HISTORY owner v{schema} 不接受字段 {key}。"),
            ));
        }
    }
    let actual: Vec<&str> = object.iter().map(|(key, _)| key).collect();
    if actual.as_slice() != expected {
        return Err(schema_invalid(
            path,
            "HISTORY owner JSON 字段顺序或必需字段集合不匹配。",
        ));
    }
    Ok(())
}

fn validate_history_owner_slots(
    schema: u32,
    present: [bool; 5],
    path: &str,
) -> Result<(), ParserIssue> {
    let [catalog, quotes, fund_book, fund_runtime, dividend] = present;
    let valid = match schema {
        1 => !catalog && !quotes && !fund_book && !fund_runtime && !dividend,
        2 => catalog && !quotes && !fund_book && !fund_runtime && !dividend,
        3 => catalog && quotes && !fund_book && !fund_runtime && !dividend,
        4 => catalog && quotes && fund_book && !fund_runtime && !dividend,
        5 => catalog && quotes && fund_book && fund_runtime && !dividend,
        6 => catalog && quotes && dividend && (!fund_runtime || fund_book),
        _ => false,
    };
    if valid {
        Ok(())
    } else {
        Err(schema_invalid(
            path,
            format!("HISTORY owner v{schema} 的可选载荷槽位组合非法。"),
        ))
    }
}

#[allow(clippy::too_many_arguments)]
fn compute_history_owner_hash(
    schema: u32,
    encoding: u32,
    generation_id: &str,
    live_payload_hash: &str,
    live_state_hash: &str,
    present: &[bool; 5],
    legacy_present: bool,
    object: &JsonObject,
    path: &str,
) -> Result<String, ParserIssue> {
    let mut writer = canonical_writer(HISTORY_OWNER_HASH_DOMAIN)?;
    writer
        .unsigned_int("schemaVersion", schema)
        .and_then(|()| writer.unsigned_int("canonicalEncodingVersion", encoding))
        .map_err(|error| schema_invalid(path, format!("HISTORY owner 哈希编码失败：{error}")))?;
    canonical_text(&mut writer, HISTORY_OWNER_KIND)?;
    canonical_text(&mut writer, generation_id)?;
    writer
        .hash_reference("liveRuntimePayloadHash", live_payload_hash)
        .map_err(|error| schema_invalid(path, format!("HISTORY owner 哈希编码失败：{error}")))?;
    canonical_text(&mut writer, "liveRuntimeStateHash")?;
    canonical_text(&mut writer, live_state_hash)?;
    let slots = [
        (
            2u32,
            0usize,
            "productCatalog",
            "productCatalogPayloadHash",
            "product_catalog_payload_hash",
        ),
        (
            3u32,
            1usize,
            "productQuotes",
            "productQuotePayloadHash",
            "product_quote_payload_hash",
        ),
        (
            4u32,
            2usize,
            "fundBook",
            "fundBookPayloadHash",
            "fund_book_payload_hash",
        ),
        (
            5u32,
            3usize,
            "fundRuntime",
            "fundRuntimePayloadHash",
            "fund_runtime_payload_hash",
        ),
        (
            6u32,
            4usize,
            "dividendRuntime",
            "dividendRuntimePayloadHash",
            "dividend_runtime_payload_hash",
        ),
    ];
    for (minimum_schema, index, label, hash_tag, hash_key) in slots {
        if schema < minimum_schema {
            continue;
        }
        if present[index] {
            canonical_text(&mut writer, &format!("{label}:present"))?;
            let hash = require_raw_hash_field(object, hash_key, path)?;
            writer.hash_reference(hash_tag, &hash).map_err(|error| {
                schema_invalid(path, format!("HISTORY owner 哈希编码失败：{error}"))
            })?;
        } else {
            canonical_text(&mut writer, &format!("{label}:none"))?;
        }
    }
    if legacy_present {
        canonical_text(&mut writer, "legacyHistory:present")?;
        let hash = require_raw_hash_field(object, "legacy_history_payload_hash", path)?;
        writer
            .hash_reference("legacyHistoryPayloadHash", &hash)
            .map_err(|error| {
                schema_invalid(path, format!("HISTORY owner 哈希编码失败：{error}"))
            })?;
    } else {
        canonical_text(&mut writer, "legacyHistory:none")?;
    }
    Ok(writer.finish_hex())
}

fn parse_java_i32_nonnegative(value: &str, path: &str) -> Result<i32, ParserIssue> {
    let parsed = value
        .parse::<i32>()
        .map_err(|_| schema_invalid(path, "stage1 HISTORY 字段不是 Java 32 位整数文本。"))?;
    if parsed < 0 {
        return Err(schema_invalid(path, "stage1 HISTORY 字段不得为负。"));
    }
    Ok(parsed)
}

fn parse_java_i64_nonnegative(value: &str, path: &str) -> Result<i64, ParserIssue> {
    let parsed = parse_java_i64(value, path)?;
    if parsed < 0 {
        return Err(schema_invalid(path, "stage1 HISTORY 字段不得为负。"));
    }
    Ok(parsed)
}

fn parse_java_i64(value: &str, path: &str) -> Result<i64, ParserIssue> {
    value
        .parse::<i64>()
        .map_err(|_| schema_invalid(path, "stage1 HISTORY 字段不是 Java 64 位整数文本。"))
}

fn validate_stage1_identifier(value: &str, path: &str) -> Result<(), ParserIssue> {
    if value.is_empty() || value.len() > 192 || !is_visible_ascii(value) {
        return Err(schema_invalid(
            path,
            "stage1 HISTORY 标识必须为 1 到 192 个可见 ASCII 字符。",
        ));
    }
    Ok(())
}

fn parse_history_placeholder(
    object: &JsonObject,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    require_exact_keys(object, PLACEHOLDER_KEYS, path)?;
    let schema = required_u32(object, "schema_version", path)?;
    let encoding = required_u32(object, "canonical_encoding_version", path)?;
    outcome.version = Some(schema);
    if schema != 1 || encoding != 1 {
        return Err(unsupported(
            path,
            format!(
                "UNSUPPORTED HISTORY placeholder versions schema={schema}, encoding={encoding}."
            ),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeDomainPlaceholderCodec.java:SCHEMA_VERSION",
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeDomainPlaceholderCodec.java:CANONICAL_ENCODING_VERSION",
            ],
        ));
    }
    let domain = required_string(object, "domain", path)?;
    if domain != "history" {
        return Err(ParserIssue::conflict(
            LegacyIssueCode::DomainHashMismatch,
            format!("{path}.domain"),
            "HISTORY 占位符 domain 必须为 history。",
        ));
    }
    let expected_hash = hash_text("SXB_RUNTIME_DOMAIN_PLACEHOLDER_V1|history|1|1");
    let actual_hash = required_string(object, "state_hash", path)?;
    if !is_prefixed_sha256(&actual_hash) || actual_hash != expected_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DomainHashMismatch,
            format!("{path}.state_hash"),
            "HISTORY 显式占位符 state_hash 与规范载荷不一致。",
        ));
    }
    outcome.history_kind = Some(LegacyHistoryKind::Placeholder);
    Ok(())
}

fn parse_history_wrapper(
    source: &str,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    let prefix = source.split('\n').next().unwrap_or(source);
    let Some(version) = prefix
        .strip_prefix("SXB-RUST-LIVE-V")
        .and_then(|value| value.parse::<u32>().ok())
    else {
        return Err(schema_invalid(
            &format!("{path}.prefix"),
            "HISTORY 前缀无法解析为 SXB-RUST-LIVE-V<version>。",
        ));
    };
    outcome.version = Some(version);
    if !(1..=6).contains(&version) {
        return Err(unsupported(
            format!("{path}.prefix"),
            format!(
                "UNSUPPORTED HISTORY version {version}; current RustLiveHistoryPartCodec accepts 1..6."
            ),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RustLiveHistoryPartCodec.java:PREFIX",
                "src/main/java/org/sectorbourse/adapters/persistence/memory/RustLiveHistoryPartCodec.java:PREFIX_V2..V6",
            ],
        ));
    }
    let expected_prefix = match version {
        1 => HISTORY_PREFIXES[0],
        2 => HISTORY_PREFIXES[1],
        3 => HISTORY_PREFIXES[2],
        4 => HISTORY_PREFIXES[3],
        5 => HISTORY_PREFIXES[4],
        6 => HISTORY_PREFIXES[5],
        _ => {
            return Err(unsupported(
                format!("{path}.prefix"),
                format!("UNSUPPORTED HISTORY version {version}."),
                &[
                    "src/main/java/org/sectorbourse/adapters/persistence/memory/RustLiveHistoryPartCodec.java:PREFIX..PREFIX_V6",
                ],
            ));
        }
    };
    if prefix != expected_prefix {
        return Err(schema_invalid(
            &format!("{path}.prefix"),
            "HISTORY 版本前缀不是规范文本。",
        ));
    }
    if source.contains('\r') {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::ControlCharacter,
            path,
            "HISTORY 包装器不得包含 CR 控制字符。",
        ));
    }
    let segments: Vec<&str> = source.split('\n').collect();
    let (hash_count, payload_count) = match version {
        1 => (1usize, 1usize),
        2 => (2, 2),
        3 => (3, 3),
        4 | 5 => (4, 4),
        6 => (5, 5),
        _ => (0, 0),
    };
    let expected_segments = 1usize
        .checked_add(hash_count)
        .and_then(|value| value.checked_add(payload_count))
        .ok_or_else(|| schema_invalid(path, "HISTORY 段数计算溢出。"))?;
    if segments.len() < expected_segments {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::TruncatedJson,
            path,
            format!(
                "HISTORY v{version} 被截断：期望 {expected_segments} 段，实际 {} 段。",
                segments.len()
            ),
        ));
    }
    if segments.len() > expected_segments {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::HistoryHashMismatch,
            path,
            format!(
                "HISTORY v{version} 含多余段：期望 {expected_segments} 段，实际 {} 段。",
                segments.len()
            ),
        ));
    }
    let (_, remainder) = segments.split_at(1);
    let (hashes, payloads) = remainder.split_at(hash_count);
    for (index, (hash, payload)) in hashes.iter().zip(payloads.iter()).enumerate() {
        let payload_path = format!("{path}.payloads[{index}]");
        if payload.is_empty() {
            return Err(ParserIssue::missing(
                LegacyIssueCode::MissingField,
                payload_path,
                "HISTORY payload 为空。",
            ));
        }
        if *payload == "none" {
            if version == 6 && index == 3 && *hash == "none" {
                continue;
            }
            return Err(ParserIssue::rejection(
                LegacyIssueCode::HistoryHashMismatch,
                payload_path,
                "HISTORY 保留哨兵 none 只允许出现在 v6 基金槽位。",
            ));
        }
        if *hash == "none" || !is_prefixed_sha256(hash) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::HistoryHashMismatch,
                format!("{path}.hashes[{index}]"),
                "HISTORY 段哈希格式非法。",
            ));
        }
        if *hash != hash_text(payload) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::HistoryHashMismatch,
                format!("{path}.hashes[{index}]"),
                "HISTORY 段哈希与对应 payload 不一致。",
            ));
        }
        reject_embedded_history_wrapper(payload, &payload_path)?;
        let _ = parse_json_document(payload, &payload_path)?;
    }
    outcome.history_kind = Some(LegacyHistoryKind::RustLiveWrapper);
    Ok(())
}

fn reject_embedded_history_wrapper(payload: &str, path: &str) -> Result<(), ParserIssue> {
    if HISTORY_PREFIXES
        .iter()
        .any(|prefix| payload.starts_with(&format!("{prefix}\n")))
    {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::HistoryHashMismatch,
            path,
            "HISTORY payload 不得再次嵌入 HISTORY 包装器。",
        ));
    }
    Ok(())
}

fn parse_journal(
    source: &str,
    path: &str,
    outcome: &mut DomainParseOutcome,
) -> Result<(), ParserIssue> {
    let object = parse_json_object(source, path)?;
    let schema = required_string(&object, "schema", path)?;
    let Some(version_text) = schema.strip_prefix("sector_bourse.journal.v") else {
        return Err(schema_invalid(
            &format!("{path}.schema"),
            "JOURNAL schema 必须是 sector_bourse.journal.v<version>。",
        ));
    };
    let Some(version) = version_text.parse::<u32>().ok() else {
        return Err(schema_invalid(
            &format!("{path}.schema"),
            "JOURNAL schema 版本不是十进制整数。",
        ));
    };
    if version.to_string() != version_text {
        return Err(schema_invalid(
            &format!("{path}.schema"),
            "JOURNAL schema 版本含非规范前导零或符号。",
        ));
    }
    outcome.version = Some(version);
    if !(1..=5).contains(&version) {
        return Err(unsupported(
            format!("{path}.schema"),
            format!(
                "UNSUPPORTED JOURNAL schema version {version}; current SectorBourseJournalCodec accepts 1..5."
            ),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/SectorBourseJournalCodec.java:SCHEMA_V1..V5",
            ],
        ));
    }
    validate_journal_root_keys(&object, version, path)?;

    let opening = required_object_value(&object, "opening_balance", path)?;
    let (opening_basis_id, opening_hash) =
        validate_opening_journal(opening, &format!("{path}.opening_balance"))?;
    outcome.facts.journal_opening_basis_id = Some(opening_basis_id);

    let wallet = object
        .get("wallet_journal")
        .map(|value| {
            let wallet_object = value.as_object().ok_or_else(|| {
                schema_invalid(
                    &format!("{path}.wallet_journal"),
                    "wallet_journal 必须是对象。",
                )
            })?;
            validate_wallet_journal(wallet_object, &format!("{path}.wallet_journal"))
        })
        .transpose()?;

    let bindings = object
        .get("company_catalog_bindings")
        .map(|value| validate_bindings(value, &format!("{path}.company_catalog_bindings")))
        .transpose()?;

    let archive = object
        .get("company_news_archive")
        .map(|value| validate_archive(value, &format!("{path}.company_news_archive")))
        .transpose()?;

    let ledger = object
        .get("industry_disruption_ledger")
        .map(|value| validate_ledger(value, &format!("{path}.industry_disruption_ledger")))
        .transpose()?;

    let campaign_configuration = object
        .get("campaign_start_configuration")
        .map(|value| {
            validate_campaign_configuration(value, &format!("{path}.campaign_start_configuration"))
        })
        .transpose()?;

    let expected_snapshot_hash = compute_journal_hash(
        &opening_hash,
        wallet.as_deref(),
        bindings.as_deref(),
        archive.as_ref().map(|value| (value.0, &value.1)),
        ledger.as_ref().map(|value| value.1.as_str()),
        campaign_configuration.as_deref(),
    )?;
    let stored_snapshot_hash = required_string(&object, "snapshot_hash", path)?;
    if !is_raw_sha256(&stored_snapshot_hash) || stored_snapshot_hash != expected_snapshot_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::JournalHashMismatch,
            format!("{path}.snapshot_hash"),
            "JOURNAL snapshot_hash 与规范组合载荷重算结果不一致。",
        ));
    }
    Ok(())
}

fn validate_journal_root_keys(
    object: &JsonObject,
    version: u32,
    path: &str,
) -> Result<(), ParserIssue> {
    let mut allowed = vec!["schema", "opening_balance", "snapshot_hash"];
    let mut required = vec!["schema", "opening_balance", "snapshot_hash"];
    if object.contains_key("wallet_journal") {
        allowed.push("wallet_journal");
    }
    match version {
        1 => {}
        2 => {
            allowed.push("company_catalog_bindings");
            required.push("company_catalog_bindings");
        }
        3 => {
            allowed.push("company_catalog_bindings");
            allowed.push("company_news_archive");
            required.push("company_news_archive");
        }
        4 => {
            allowed.push("company_catalog_bindings");
            allowed.push("company_news_archive");
            allowed.push("industry_disruption_ledger");
            required.push("company_news_archive");
            required.push("industry_disruption_ledger");
        }
        5 => {
            allowed.push("company_catalog_bindings");
            allowed.push("company_news_archive");
            allowed.push("industry_disruption_ledger");
            allowed.push("campaign_start_configuration");
            required.push("campaign_start_configuration");
            if object.contains_key("industry_disruption_ledger")
                && !object.contains_key("company_news_archive")
            {
                return Err(ParserIssue::missing(
                    LegacyIssueCode::MissingField,
                    format!("{path}.company_news_archive"),
                    "JOURNAL v5 携带停产基线时缺少 company_news_archive。",
                ));
            }
        }
        _ => {
            return Err(schema_invalid(path, "JOURNAL schema 版本不受支持。"));
        }
    }
    require_allowed_and_required_keys(object, &allowed, &required, path)
}

fn validate_opening_journal(
    object: &JsonObject,
    path: &str,
) -> Result<(String, String), ParserIssue> {
    require_exact_keys(object, OPENING_JOURNAL_KEYS, path)?;
    let schema = required_string(object, "schema", path)?;
    if schema != "sector_bourse.opening_intent_journal.v1" {
        return Err(unsupported(
            format!("{path}.schema"),
            format!("UNSUPPORTED opening journal schema {schema}."),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/OpeningBalanceIntentJournalCodec.java:SCHEMA",
            ],
        ));
    }
    let opening_basis_id = required_identifier(object, "opening_basis_id", path)?;
    let stored_hash = required_string(object, "snapshot_hash", path)?;
    if !is_raw_sha256(&stored_hash) {
        return Err(schema_invalid(
            &format!("{path}.snapshot_hash"),
            "opening journal snapshot_hash 必须是 64 位小写十六进制。",
        ));
    }
    let intents = required_array(object, "intents", path)?;
    let mut previous_id: Option<String> = None;
    let mut intent_hashes = Vec::with_capacity(intents.len());
    for (index, value) in intents.iter().enumerate() {
        let intent_path = format!("{path}.intents[{index}]");
        let intent = value
            .as_object()
            .ok_or_else(|| schema_invalid(&intent_path, "opening intent 必须是对象。"))?;
        require_exact_keys(intent, OPENING_INTENT_KEYS, &intent_path)?;
        let intent_id = required_identifier(intent, "intent_id", &intent_path)?;
        if let Some(previous) = &previous_id {
            if previous >= &intent_id {
                return Err(ParserIssue::conflict(
                    LegacyIssueCode::DuplicateDomain,
                    format!("{intent_path}.intent_id"),
                    "opening intents 必须按 intent_id 严格递增且不得重复。",
                ));
            }
        }
        previous_id = Some(intent_id);
        let _frozen = require_raw_hash_field(intent, "frozen_evidence_hash", &intent_path)?;
        let intent_hash = require_raw_hash_field(intent, "intent_hash", &intent_path)?;
        let status = required_string(intent, "status", &intent_path)?;
        if !matches!(status.as_str(), "PREPARED" | "APPLIED" | "ABANDONED") {
            return Err(schema_invalid(
                &format!("{intent_path}.status"),
                "opening intent status 非法。",
            ));
        }
        let request = required_object_value(intent, "request", &intent_path)?;
        require_exact_keys(
            request,
            OPENING_REQUEST_KEYS,
            &format!("{intent_path}.request"),
        )?;
        let request_basis = required_identifier(
            request,
            "opening_basis_id",
            &format!("{intent_path}.request"),
        )?;
        if request_basis != opening_basis_id {
            return Err(ParserIssue::conflict(
                LegacyIssueCode::CrossDomainConflict,
                format!("{intent_path}.request.opening_basis_id"),
                "opening intent 使用了不同的 opening_basis_id。",
            ));
        }
        for field in [
            "lineage_id",
            "account_id",
            "source_kind",
            "source_version",
            "policy_version",
        ] {
            let _ = required_string(request, field, &format!("{intent_path}.request"))?;
        }
        let amount = required_i64(
            request,
            "amount_minor_units",
            &format!("{intent_path}.request"),
        )?;
        if amount < 0 {
            return Err(schema_invalid(
                &format!("{intent_path}.request.amount_minor_units"),
                "opening amount_minor_units 不得为负。",
            ));
        }
        require_raw_hash_value(
            &required_string(
                request,
                "source_evidence_hash",
                &format!("{intent_path}.request"),
            )?,
            &format!("{intent_path}.request.source_evidence_hash"),
        )?;
        let game_day = required_i64(request, "game_day", &format!("{intent_path}.request"))?;
        if game_day < 0 {
            return Err(schema_invalid(
                &format!("{intent_path}.request.game_day"),
                "opening game_day 不得为负。",
            ));
        }
        let claim = intent.get("claim");
        match (status.as_str(), claim) {
            ("APPLIED", Some(JsonValue::Object(claim_object))) => {
                require_exact_keys(
                    claim_object,
                    OPENING_CLAIM_KEYS,
                    &format!("{intent_path}.claim"),
                )?;
                let claim_status =
                    required_string(claim_object, "status", &format!("{intent_path}.claim"))?;
                if !matches!(claim_status.as_str(), "POSTED" | "POSTED_ZERO") {
                    return Err(schema_invalid(
                        &format!("{intent_path}.claim.status"),
                        "opening claim status 非法。",
                    ));
                }
                let ledger_id = claim_object.get("ledger_transaction_id");
                if claim_status == "POSTED" && !matches!(ledger_id, Some(JsonValue::String(_))) {
                    return Err(schema_invalid(
                        &format!("{intent_path}.claim.ledger_transaction_id"),
                        "POSTED claim 必须有 ledger_transaction_id。",
                    ));
                }
                if claim_status == "POSTED_ZERO" && !matches!(ledger_id, Some(JsonValue::Null)) {
                    return Err(schema_invalid(
                        &format!("{intent_path}.claim.ledger_transaction_id"),
                        "POSTED_ZERO claim 的 ledger_transaction_id 必须为 null。",
                    ));
                }
            }
            ("APPLIED", _) => {
                return Err(ParserIssue::missing(
                    LegacyIssueCode::MissingField,
                    format!("{intent_path}.claim"),
                    "APPLIED opening intent 缺少 claim 对象。",
                ));
            }
            (_, Some(JsonValue::Null)) | (_, None) => {}
            (_, Some(_)) => {
                return Err(ParserIssue::conflict(
                    LegacyIssueCode::CrossDomainConflict,
                    format!("{intent_path}.claim"),
                    "非 APPLIED opening intent 不得携带 claim。",
                ));
            }
        }
        intent_hashes.push(intent_hash);
    }
    let computed = compute_opening_journal_hash(&opening_basis_id, &intent_hashes)?;
    if computed != stored_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::JournalHashMismatch,
            format!("{path}.snapshot_hash"),
            "opening journal snapshot_hash 与 intent_hash 顺序不一致。",
        ));
    }
    Ok((opening_basis_id, stored_hash))
}

fn validate_wallet_journal(object: &JsonObject, path: &str) -> Result<String, ParserIssue> {
    require_exact_ordered_keys(object, WALLET_JOURNAL_KEYS, path)?;
    let schema = required_string(object, "schema", path)?;
    if schema != "sector_bourse.wallet_saga_journal.v1" {
        return Err(unsupported(
            format!("{path}.schema"),
            format!("UNSUPPORTED wallet journal schema {schema}."),
            &[
                "src/main/java/org/sectorbourse/adapters/persistence/memory/WalletIntentJournalCodec.java:SCHEMA",
            ],
        ));
    }
    let intents = required_array(object, "intents", path)?;
    if intents.is_empty() {
        return Err(schema_invalid(
            &format!("{path}.intents"),
            "wallet_journal 出现时必须非空（空钱包必须省略该键）。",
        ));
    }
    let stored_hash = required_string(object, "snapshot_hash", path)?;
    if !is_prefixed_sha256(&stored_hash) {
        return Err(schema_invalid(
            &format!("{path}.snapshot_hash"),
            "wallet journal snapshot_hash 必须是 sha256: 加 64 位小写十六进制。",
        ));
    }
    let mut previous_id: Option<String> = None;
    let mut normalized = Vec::with_capacity(intents.len());
    for (index, value) in intents.iter().enumerate() {
        let intent_path = format!("{path}.intents[{index}]");
        let intent = value
            .as_object()
            .ok_or_else(|| schema_invalid(&intent_path, "wallet intent 必须是对象。"))?;
        require_exact_ordered_keys(intent, WALLET_INTENT_KEYS, &intent_path)?;
        let wallet_id = required_identifier(intent, "wallet_intent_id", &intent_path)?;
        if let Some(previous) = &previous_id {
            if previous >= &wallet_id {
                return Err(ParserIssue::conflict(
                    LegacyIssueCode::DuplicateDomain,
                    format!("{intent_path}.wallet_intent_id"),
                    "wallet intents 必须按 wallet_intent_id 严格递增且不得重复。",
                ));
            }
        }
        previous_id = Some(wallet_id);
        let mut fields = Vec::with_capacity(23);
        fields.push(required_string(intent, "wallet_intent_id", &intent_path)?);
        fields.push(required_string(intent, "account_id", &intent_path)?);
        fields.push(nullable_text_or_none(
            intent,
            "repayment_intent_id",
            &intent_path,
        )?);
        for field in [
            "requested_wallet_debit_minor_units",
            "expected_wallet_delta_minor_units",
            "expected_deposit_minor_units",
        ] {
            fields.push(required_i64(intent, field, &intent_path)?.to_string());
        }
        fields.push(nullable_integer_or_none(
            intent,
            "observed_delta_minor_units",
            &intent_path,
        )?);
        for field in [
            "action_id",
            "deposit_transaction_id",
            "repayment_transaction_id",
            "loan_repayment_transaction_id",
            "compensation_id",
        ] {
            fields.push(required_string(intent, field, &intent_path)?);
        }
        for snapshot_field in ["pre_wallet_snapshot", "post_wallet_snapshot"] {
            let snapshot = required_object_value(intent, snapshot_field, &intent_path)?;
            require_exact_ordered_keys(
                snapshot,
                WALLET_SNAPSHOT_KEYS,
                &format!("{intent_path}.{snapshot_field}"),
            )?;
            fields.push(required_string(
                snapshot,
                "account_id",
                &format!("{intent_path}.{snapshot_field}"),
            )?);
            fields.push(
                required_i64(
                    snapshot,
                    "balance_minor_units",
                    &format!("{intent_path}.{snapshot_field}"),
                )?
                .to_string(),
            );
        }
        fields.push(required_i64(intent, "ledger_tick", &intent_path)?.to_string());
        fields.push(required_string(intent, "mode", &intent_path)?);
        fields.push(
            required_i64(
                intent,
                "unfunded_mandatory_obligation_minor_units",
                &intent_path,
            )?
            .to_string(),
        );
        fields.push(required_string(intent, "state", &intent_path)?);
        fields.push(nullable_text_or_none(
            intent,
            "ledger_rejection_code",
            &intent_path,
        )?);
        fields.push(nullable_text_or_none(
            intent,
            "recovery_diagnostic_code",
            &intent_path,
        )?);
        normalized.push(fields);
    }
    let body = encode_wallet_body_without_hash(object)?;
    let body_hash = hash_text(&body);
    if stored_hash != body_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::JournalHashMismatch,
            format!("{path}.snapshot_hash"),
            "wallet journal snapshot_hash 与不含该字段的规范 JSON 正文哈希不一致。",
        ));
    }
    compute_wallet_journal_hash(&normalized)
}

fn encode_wallet_body_without_hash(object: &JsonObject) -> Result<String, ParserIssue> {
    let mut body = String::from("{");
    let mut first = true;
    for (key, value) in object.iter() {
        if key == "snapshot_hash" {
            continue;
        }
        if !first {
            body.push(',');
        }
        append_json_string(&mut body, key);
        body.push(':');
        append_json_value(&mut body, value)?;
        first = false;
    }
    body.push('}');
    Ok(body)
}

fn append_json_value(target: &mut String, value: &JsonValue) -> Result<(), ParserIssue> {
    match value {
        JsonValue::Null => target.push_str("null"),
        JsonValue::Bool(true) => target.push_str("true"),
        JsonValue::Bool(false) => target.push_str("false"),
        JsonValue::Integer(value) => target.push_str(&value.to_string()),
        JsonValue::String(value) => append_json_string(target, value),
        JsonValue::Array(values) => {
            target.push('[');
            for (index, value) in values.iter().enumerate() {
                if index > 0 {
                    target.push(',');
                }
                append_json_value(target, value)?;
            }
            target.push(']');
        }
        JsonValue::Object(object) => {
            target.push('{');
            for (index, (key, value)) in object.iter().enumerate() {
                if index > 0 {
                    target.push(',');
                }
                append_json_string(target, key);
                target.push(':');
                append_json_value(target, value)?;
            }
            target.push('}');
        }
    }
    Ok(())
}

fn validate_bindings(value: &JsonValue, path: &str) -> Result<Vec<(String, String)>, ParserIssue> {
    let entries = value
        .as_array()
        .ok_or_else(|| schema_invalid(path, "company_catalog_bindings 必须是数组。"))?;
    if entries.is_empty() {
        return Err(schema_invalid(
            path,
            "journal v2+ company_catalog_bindings 不得为空。",
        ));
    }
    let mut result = Vec::with_capacity(entries.len());
    let mut previous_legacy: Option<String> = None;
    for (index, value) in entries.iter().enumerate() {
        let item_path = format!("{path}[{index}]");
        let object = value
            .as_object()
            .ok_or_else(|| schema_invalid(&item_path, "binding 必须是对象。"))?;
        require_exact_keys(object, BINDING_KEYS, &item_path)?;
        let legacy = required_identifier(object, "legacy_company_id", &item_path)?;
        let portable = required_identifier(object, "portable_company_id", &item_path)?;
        if legacy.len() > 128 || !is_journal_string(&legacy) {
            return Err(schema_invalid(
                &format!("{item_path}.legacy_company_id"),
                "legacy_company_id 必须为 1 到 128 个可见 ASCII，且不得包含引号或反斜线。",
            ));
        }
        if !is_journal_string(&portable) {
            return Err(schema_invalid(
                &format!("{item_path}.portable_company_id"),
                "portable_company_id 不得包含引号或反斜线。",
            ));
        }
        if let Some(previous) = &previous_legacy {
            if previous >= &legacy {
                let conflict = previous == &legacy;
                return Err(if conflict {
                    ParserIssue::conflict(
                        LegacyIssueCode::CrossDomainConflict,
                        format!("{item_path}.legacy_company_id"),
                        "company_catalog_bindings 对同一 legacy_company_id 给出重复绑定。",
                    )
                } else {
                    schema_invalid(
                        &item_path,
                        "company_catalog_bindings 必须按 legacy_company_id 严格递增。",
                    )
                });
            }
        }
        let valid_portable = portable.strip_prefix("company.v1.").is_some_and(|suffix| {
            suffix.len() == 64
                && suffix
                    .bytes()
                    .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        });
        if !valid_portable {
            return Err(schema_invalid(
                &format!("{item_path}.portable_company_id"),
                "portable_company_id 必须是 company.v1. 加 64 位小写十六进制。",
            ));
        }
        previous_legacy = Some(legacy.clone());
        result.push((legacy, portable));
    }
    Ok(result)
}

fn validate_archive(value: &JsonValue, path: &str) -> Result<(bool, String), ParserIssue> {
    let object = value
        .as_object()
        .ok_or_else(|| schema_invalid(path, "company_news_archive 必须是对象。"))?;
    require_exact_keys(object, ARCHIVE_KEYS, path)?;
    let entries = required_array(object, "entries", path)?;
    let state_hash = required_string(object, "state_hash", path)?;
    if !is_raw_sha256(&state_hash) {
        return Err(schema_invalid(
            &format!("{path}.state_hash"),
            "company_news_archive state_hash 必须是 64 位小写十六进制。",
        ));
    }
    let mut decoded_entries = Vec::with_capacity(entries.len());
    for (index, raw_entry) in entries.iter().enumerate() {
        let entry_path = format!("{path}.entries[{index}]");
        let entry = raw_entry
            .as_object()
            .ok_or_else(|| schema_invalid(&entry_path, "archive entry 必须是对象。"))?;
        require_exact_keys(entry, ENTRY_KEYS, &entry_path)?;
        let company_id = required_journal_string(entry, "company_id", &entry_path)?;
        let market_id = optional_journal_string_or_empty(entry, "market_id", &entry_path)?;
        let game_day = required_i64(entry, "game_day", &entry_path)?;
        let tick = required_i64(entry, "tick", &entry_path)?;
        let kind = required_journal_string(entry, "kind", &entry_path)?;
        let source_id = required_journal_string(entry, "source_id", &entry_path)?;
        let source_hash = required_string(entry, "source_hash", &entry_path)?;
        require_raw_hash_value(&source_hash, &format!("{entry_path}.source_hash"))?;
        let signal_kind = optional_journal_string_or_empty(entry, "signal_kind", &entry_path)?;
        let pressure =
            optional_integer_text_or_empty(entry, "effective_pressure_delta_bps", &entry_path)?;
        let lifecycle = optional_journal_string_or_empty(entry, "lifecycle_reason", &entry_path)?;
        let pressure = if pressure.is_empty() {
            None
        } else {
            Some(pressure.parse::<i64>().map_err(|_| {
                schema_invalid(
                    &format!("{entry_path}.effective_pressure_delta_bps"),
                    "effective_pressure_delta_bps 不是有效有符号 64 位整数。",
                )
            })?)
        };
        let decoded = CompanyNewsArchiveEntryV1::new(
            company_id,
            (!market_id.is_empty()).then_some(market_id),
            game_day,
            tick,
            &kind,
            source_id,
            source_hash,
            (!signal_kind.is_empty()).then_some(signal_kind),
            pressure,
            (!lifecycle.is_empty()).then_some(lifecycle),
        )
        .map_err(|error| archive_parser_issue(error, &entry_path))?;
        decoded_entries.push(decoded);
    }
    let snapshot = CompanyNewsArchiveSnapshotV1::from_ordered(decoded_entries)
        .map_err(|error| archive_parser_issue(error, path))?;
    if snapshot.state_hash() != state_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::JournalHashMismatch,
            format!("{path}.state_hash"),
            "company_news_archive state_hash 与条目重算结果不一致。",
        ));
    }
    Ok((!entries.is_empty(), state_hash))
}

fn archive_parser_issue(error: CompanyNewsArchiveErrorV1, path: &str) -> ParserIssue {
    let message = match error {
        CompanyNewsArchiveErrorV1::InvalidEntry => "archive entry 字段不闭合或格式非法。",
        CompanyNewsArchiveErrorV1::DuplicateIdentity => "company_news_archive 包含重复 entryId。",
        CompanyNewsArchiveErrorV1::InvalidOrder => {
            "company_news_archive entries 未按规范顺序严格递增。"
        }
        CompanyNewsArchiveErrorV1::InvalidPage => "company_news_archive 分页字段非法。",
        CompanyNewsArchiveErrorV1::CanonicalEncoding => "company_news_archive 规范哈希编码失败。",
    };
    schema_invalid(path, message)
}

fn validate_ledger(value: &JsonValue, path: &str) -> Result<(bool, String), ParserIssue> {
    let object = value
        .as_object()
        .ok_or_else(|| schema_invalid(path, "industry_disruption_ledger 必须是对象。"))?;
    require_exact_keys(object, LEDGER_KEYS, path)?;
    let day = required_i64(object, "last_game_day", path)?;
    if day < 0 {
        return Err(schema_invalid(
            &format!("{path}.last_game_day"),
            "industry_disruption_ledger last_game_day 不得为负。",
        ));
    }
    let facilities = required_array(object, "facilities", path)?;
    let observation_hash = require_raw_hash_field(object, "observation_hash", path)?;
    let state_hash = require_raw_hash_field(object, "state_hash", path)?;
    let mut facility_hashes = Vec::with_capacity(facilities.len());
    let mut previous_id: Option<String> = None;
    for (index, raw_facility) in facilities.iter().enumerate() {
        let facility_path = format!("{path}.facilities[{index}]");
        let facility = raw_facility
            .as_object()
            .ok_or_else(|| schema_invalid(&facility_path, "设施证据必须是对象。"))?;
        require_exact_keys(facility, FACILITY_KEYS, &facility_path)?;
        let facility_id = required_journal_string(facility, "facility_id", &facility_path)?;
        if let Some(previous) = &previous_id {
            if previous >= &facility_id {
                let conflict = previous == &facility_id;
                return Err(if conflict {
                    ParserIssue::conflict(
                        LegacyIssueCode::DuplicateDomain,
                        format!("{facility_path}.facility_id"),
                        "industry_disruption_ledger 包含重复 facility_id。",
                    )
                } else {
                    schema_invalid(
                        &facility_path,
                        "industry_disruption_ledger facilities 必须按 facility_id 严格递增。",
                    )
                });
            }
        }
        previous_id = Some(facility_id.clone());
        let monthly = optional_i64(facility, "monthly_income_minor_units", &facility_path)?;
        let remaining = optional_i64(facility, "remaining_disrupted_days_milli", &facility_path)?;
        let damage = optional_i64(facility, "permanent_damage_minor_units", &facility_path)?;
        let restart = optional_i64(facility, "restart_cost_minor_units", &facility_path)?;
        let functional = required_bool(facility, "functional", &facility_path)?;
        let disrupted = required_bool(facility, "disrupted", &facility_path)?;
        let mut writer = canonical_writer("SXB_INDUSTRY_DISRUPTION_FACILITY_EVIDENCE_V1")?;
        canonical_text(&mut writer, &facility_id)?;
        for optional in [monthly, remaining, damage, restart] {
            canonical_optional_long(&mut writer, optional)?;
        }
        canonical_text(&mut writer, &functional.to_string())?;
        canonical_text(&mut writer, &disrupted.to_string())?;
        facility_hashes.push(writer.finish_hex());
    }
    let mut observation = canonical_writer("SXB_INDUSTRY_DISRUPTION_OBSERVATION_SET_V1")?;
    canonical_text(&mut observation, &day.to_string())?;
    canonical_text(&mut observation, &facilities.len().to_string())?;
    for facility_hash in &facility_hashes {
        canonical_text(&mut observation, facility_hash)?;
    }
    if observation.finish_hex() != observation_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::JournalHashMismatch,
            format!("{path}.observation_hash"),
            "industry_disruption_ledger observation_hash 与设施证据重算结果不一致。",
        ));
    }
    let mut ledger = canonical_writer("SXB_INDUSTRY_DISRUPTION_LEDGER_V1")?;
    canonical_text(&mut ledger, &day.to_string())?;
    canonical_text(&mut ledger, &observation_hash)?;
    canonical_text(&mut ledger, &facilities.len().to_string())?;
    for facility_hash in &facility_hashes {
        canonical_text(&mut ledger, facility_hash)?;
    }
    if ledger.finish_hex() != state_hash {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::JournalHashMismatch,
            format!("{path}.state_hash"),
            "industry_disruption_ledger state_hash 与规范载荷重算结果不一致。",
        ));
    }
    Ok((true, state_hash))
}

fn validate_campaign_configuration(value: &JsonValue, path: &str) -> Result<String, ParserIssue> {
    let object = value
        .as_object()
        .ok_or_else(|| schema_invalid(path, "campaign_start_configuration 必须是对象。"))?;
    require_exact_keys(object, CAMPAIGN_CONFIG_KEYS, path)?;
    let schema = required_u32(object, "schema_version", path)?;
    if schema != 1 {
        return Err(unsupported(
            format!("{path}.schema_version"),
            format!("UNSUPPORTED campaign_start_configuration schema {schema}."),
            &[
                "src/main/java/org/sectorbourse/contracts/runtime/CampaignStartConfigurationV1.java:SCHEMA_VERSION",
            ],
        ));
    }
    let ticks_per_day = required_i64(object, "ticks_per_day", path)?;
    let maximum_instrument_count = required_i64(object, "maximum_instrument_count", path)?;
    if ticks_per_day <= 0 || maximum_instrument_count < 0 {
        return Err(schema_invalid(
            path,
            "ticks_per_day 必须为正整数，maximum_instrument_count 不得为负数。",
        ));
    }
    let numeric_fields = [
        "board_lot_size",
        "bootstrap_shares_outstanding_units",
        "bootstrap_fallback_price_raw",
    ];
    let mut numeric = Vec::with_capacity(numeric_fields.len());
    for field in numeric_fields {
        numeric.push(required_i64(object, field, path)?);
    }
    let boolean_fields = [
        "multi_instrument_enabled",
        "allow_player_owned",
        "allow_non_functional",
        "allow_building",
        "allow_upgrading",
    ];
    let mut booleans = Vec::with_capacity(boolean_fields.len());
    for field in boolean_fields {
        booleans.push(required_bool(object, field, path)?);
    }
    let mut enums = Vec::new();
    for field in ["eligible_roles", "eligible_kinds"] {
        let roles = required_array(object, field, path)?;
        if roles.is_empty() {
            return Err(schema_invalid(
                &format!("{path}.{field}"),
                format!("{field} 不得为空。"),
            ));
        }
        let mut seen = HashSet::new();
        let mut values = Vec::with_capacity(roles.len());
        for (index, role) in roles.iter().enumerate() {
            let text = role.as_str().ok_or_else(|| {
                schema_invalid(&format!("{path}.{field}[{index}]"), "枚举值必须是字符串。")
            })?;
            if !is_journal_string(text) {
                return Err(schema_invalid(
                    &format!("{path}.{field}[{index}]"),
                    "枚举值必须是可见 ASCII 且不得含引号或反斜线。",
                ));
            }
            if !seen.insert(text.to_owned()) {
                return Err(ParserIssue::conflict(
                    LegacyIssueCode::DuplicateDomain,
                    format!("{path}.{field}[{index}]"),
                    format!("{field} 包含重复枚举值。"),
                ));
            }
            values.push(text.to_owned());
        }
        enums.push(values);
    }
    let company_policy_version =
        required_journal_string(object, "company_projection_policy_version", path)?;
    let company_policy_hash =
        require_raw_hash_field(object, "company_projection_policy_hash", path)?;
    let valuation_policy_version =
        required_journal_string(object, "valuation_policy_version", path)?;
    let valuation_policy_hash = require_raw_hash_field(object, "valuation_policy_hash", path)?;
    let minimum_cap = required_i64(object, "minimum_market_cap_credits", path)?;
    let maximum_cap = required_i64(object, "maximum_market_cap_credits", path)?;
    if minimum_cap <= 0 || maximum_cap <= 0 || minimum_cap > maximum_cap {
        return Err(schema_invalid(
            path,
            "市值边界必须为正且 minimum_market_cap_credits 不得大于 maximum_market_cap_credits。",
        ));
    }
    let stored = require_raw_hash_field(object, "configuration_hash", path)?;
    let mut writer = canonical_writer("SECTOR_BOURSE_CAMPAIGN_START_CONFIGURATION_V1")?;
    let mut fields = vec![
        "1".to_owned(),
        ticks_per_day.to_string(),
        numeric[0].to_string(),
        numeric[1].to_string(),
        numeric[2].to_string(),
        booleans[0].to_string(),
        maximum_instrument_count.to_string(),
        company_policy_version,
    ];
    fields.extend(enums[0].iter().cloned());
    fields.push("|".to_owned());
    fields.extend(enums[1].iter().cloned());
    fields.extend([
        booleans[1].to_string(),
        booleans[2].to_string(),
        booleans[3].to_string(),
        booleans[4].to_string(),
        company_policy_hash,
        valuation_policy_version,
        minimum_cap.to_string(),
        maximum_cap.to_string(),
        valuation_policy_hash,
    ]);
    for field in &fields {
        canonical_text(&mut writer, field)?;
    }
    if writer.finish_hex() != stored {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::JournalHashMismatch,
            format!("{path}.configuration_hash"),
            "campaign_start_configuration configuration_hash 与规范字段重算结果不一致。",
        ));
    }
    Ok(stored)
}

fn compute_termination_corporate_hash(
    events_hash: &str,
    store_hash: &str,
) -> Result<String, ParserIssue> {
    let mut writer = canonical_writer("NPC_TERMINATION_DERIVED_ID_V1")?;
    canonical_text(&mut writer, "termination-corporate-part-v1")?;
    canonical_text(&mut writer, &format!("{events_hash}|{store_hash}"))?;
    Ok(writer.finish_hex())
}

fn compute_opening_journal_hash(
    opening_basis_id: &str,
    intent_hashes: &[String],
) -> Result<String, ParserIssue> {
    let mut writer = canonical_writer("SXB_OPENING_BALANCE_INTENT_JOURNAL_V1")?;
    canonical_text(&mut writer, opening_basis_id)?;
    canonical_text(&mut writer, &intent_hashes.len().to_string())?;
    for value in intent_hashes {
        canonical_text(&mut writer, value)?;
    }
    Ok(writer.finish_hex())
}

fn compute_wallet_journal_hash(fields: &[Vec<String>]) -> Result<String, ParserIssue> {
    let mut writer = canonical_writer("SXB_WALLET_SAGA_JOURNAL_V1")?;
    canonical_text(&mut writer, &fields.len().to_string())?;
    for intent_fields in fields {
        for value in intent_fields {
            canonical_text(&mut writer, value)?;
        }
    }
    Ok(writer.finish_hex())
}

fn compute_journal_hash(
    opening_hash: &str,
    wallet_hash: Option<&str>,
    bindings: Option<&[(String, String)]>,
    archive: Option<(bool, &String)>,
    ledger_hash: Option<&str>,
    campaign_configuration_hash: Option<&str>,
) -> Result<String, ParserIssue> {
    let mut writer = canonical_writer("SXB_SECTOR_BOURSE_JOURNAL_V1")?;
    canonical_text(&mut writer, opening_hash)?;
    if let Some(wallet_hash) = wallet_hash {
        canonical_text(&mut writer, "WALLET_JOURNAL")?;
        canonical_text(&mut writer, wallet_hash)?;
    }
    if let Some(bindings) = bindings {
        canonical_text(&mut writer, "COMPANY_CATALOG_BINDINGS")?;
        canonical_text(&mut writer, &bindings.len().to_string())?;
        for (legacy, portable) in bindings {
            canonical_text(&mut writer, legacy)?;
            canonical_text(&mut writer, portable)?;
        }
    }
    if let Some((non_empty, archive_hash)) = archive {
        if non_empty {
            canonical_text(&mut writer, "COMPANY_NEWS_ARCHIVE")?;
            canonical_text(&mut writer, archive_hash)?;
        }
    }
    if let Some(ledger_hash) = ledger_hash {
        canonical_text(&mut writer, "INDUSTRY_DISRUPTION_LEDGER")?;
        canonical_text(&mut writer, ledger_hash)?;
    }
    if let Some(config_hash) = campaign_configuration_hash {
        canonical_text(&mut writer, "CAMPAIGN_START_CONFIGURATION")?;
        canonical_text(&mut writer, config_hash)?;
    }
    Ok(writer.finish_hex())
}

fn canonical_writer(domain: &str) -> Result<CanonicalWriter, ParserIssue> {
    CanonicalWriter::new(domain)
        .map_err(|error| schema_invalid("$", format!("规范哈希写入器初始化失败：{error}")))
}

fn canonical_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ParserIssue> {
    writer
        .text(value)
        .map_err(|error| schema_invalid("$", format!("规范哈希文本编码失败：{error}")))
}

fn validate_compact_hashes(
    object: &JsonObject,
    payload: &str,
    path: &str,
) -> Result<(), ParserIssue> {
    let payload_chars = required_u64(object, "payload_java_chars", path)?;
    let expanded_chars = required_u64(object, "expanded_java_chars", path)?;
    if payload_chars == 0 || expanded_chars == 0 {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DeclaredLengthMismatch,
            format!("{path}.payload_java_chars"),
            "紧凑信封 payload/expanded 字符数必须为正。",
        ));
    }
    if payload_chars != utf16_len(payload)? {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DeclaredLengthMismatch,
            format!("{path}.payload_java_chars"),
            "紧凑信封 payload_java_chars 与实际字符数不一致。",
        ));
    }
    let payload_hash = required_string(object, "payload_sha256", path)?;
    if !is_prefixed_sha256(&payload_hash) || payload_hash != hash_text(payload) {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::DomainHashMismatch,
            format!("{path}.payload_sha256"),
            "紧凑信封 payload_sha256 与实际 payload 不一致。",
        ));
    }
    Ok(())
}

fn parse_json_object(source: &str, path: &str) -> Result<JsonObject, ParserIssue> {
    parse_object(source).map_err(|error| {
        let code = if error.is_duplicate_key() {
            LegacyIssueCode::JsonDuplicateKey
        } else if error.is_truncated() {
            LegacyIssueCode::TruncatedJson
        } else if error.message().contains("control character") {
            LegacyIssueCode::ControlCharacter
        } else {
            LegacyIssueCode::JsonSyntaxInvalid
        };
        ParserIssue::rejection(
            code,
            path,
            format!("严格 JSON 解析失败：{}", error.message()),
        )
    })
}

fn parse_json_document(source: &str, path: &str) -> Result<JsonValue, ParserIssue> {
    parse_document(source).map_err(|error| {
        let code = if error.is_duplicate_key() {
            LegacyIssueCode::JsonDuplicateKey
        } else if error.is_truncated() {
            LegacyIssueCode::TruncatedJson
        } else if error.message().contains("control character") {
            LegacyIssueCode::ControlCharacter
        } else {
            LegacyIssueCode::JsonSyntaxInvalid
        };
        ParserIssue::rejection(
            code,
            path,
            format!("严格 JSON 解析失败：{}", error.message()),
        )
    })
}

fn require_exact_keys(
    object: &JsonObject,
    expected: &[&str],
    path: &str,
) -> Result<(), ParserIssue> {
    for key in expected {
        if !object.contains_key(key) {
            return Err(ParserIssue::missing(
                LegacyIssueCode::MissingField,
                format!("{path}.{key}"),
                format!("缺少必需字段 {key}。"),
            ));
        }
    }
    for (key, _) in object.iter() {
        if !expected.contains(&key) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::SchemaInvalid,
                format!("{path}.{key}"),
                format!("固定 schema 不接受未知字段 {key}。"),
            ));
        }
    }
    Ok(())
}

fn require_exact_ordered_keys(
    object: &JsonObject,
    expected: &[&str],
    path: &str,
) -> Result<(), ParserIssue> {
    for key in expected {
        if !object.contains_key(key) {
            return Err(ParserIssue::missing(
                LegacyIssueCode::MissingField,
                format!("{path}.{key}"),
                format!("缺少必需字段 {key}。"),
            ));
        }
    }
    let actual: Vec<&str> = object.iter().map(|(key, _)| key).collect();
    for key in &actual {
        if !expected.contains(key) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::SchemaInvalid,
                format!("{path}.{key}"),
                format!("固定 schema 不接受未知字段 {key}。"),
            ));
        }
    }
    if actual != expected {
        return Err(schema_invalid(
            path,
            "JSON 字段顺序不符合固定 canonical schema。",
        ));
    }
    Ok(())
}

fn require_allowed_and_required_keys(
    object: &JsonObject,
    allowed: &[&str],
    required: &[&str],
    path: &str,
) -> Result<(), ParserIssue> {
    for key in required {
        if !object.contains_key(key) {
            return Err(ParserIssue::missing(
                LegacyIssueCode::MissingField,
                format!("{path}.{key}"),
                format!("缺少必需字段 {key}。"),
            ));
        }
    }
    for (key, _) in object.iter() {
        if !allowed.contains(&key) {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::SchemaInvalid,
                format!("{path}.{key}"),
                format!("该 JOURNAL 版本不接受字段 {key}。"),
            ));
        }
    }
    Ok(())
}

fn required_value<'a>(
    object: &'a JsonObject,
    key: &str,
    path: &str,
) -> Result<&'a JsonValue, ParserIssue> {
    object.get(key).ok_or_else(|| {
        ParserIssue::missing(
            LegacyIssueCode::MissingField,
            format!("{path}.{key}"),
            format!("缺少必需字段 {key}。"),
        )
    })
}

fn required_string(object: &JsonObject, key: &str, path: &str) -> Result<String, ParserIssue> {
    required_value(object, key, path)?
        .as_str()
        .map(str::to_owned)
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是字符串。")))
}

fn required_identifier(object: &JsonObject, key: &str, path: &str) -> Result<String, ParserIssue> {
    let value = required_string(object, key, path)?;
    validate_identifier_value(&format!("{path}.{key}"), &value)?;
    Ok(value)
}

fn validate_identifier_value(path: &str, value: &str) -> Result<(), ParserIssue> {
    if contains_control(value) {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::ControlCharacter,
            path,
            "标识包含控制字符。",
        ));
    }
    if value.is_empty() || !is_visible_ascii(value) {
        return Err(schema_invalid(
            path,
            "标识必须是非空可见 ASCII 且不含空格。",
        ));
    }
    Ok(())
}

fn required_u32(object: &JsonObject, key: &str, path: &str) -> Result<u32, ParserIssue> {
    let value = required_i64(object, key, path)?;
    u32::try_from(value).map_err(|_| {
        schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 超出无符号 32 位范围。"),
        )
    })
}

fn required_u64(object: &JsonObject, key: &str, path: &str) -> Result<u64, ParserIssue> {
    let value = required_i64(object, key, path)?;
    u64::try_from(value)
        .map_err(|_| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是非负整数。")))
}

fn required_i64(object: &JsonObject, key: &str, path: &str) -> Result<i64, ParserIssue> {
    required_value(object, key, path)?
        .as_i64()
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是整数。")))
}

fn required_bool(object: &JsonObject, key: &str, path: &str) -> Result<bool, ParserIssue> {
    required_value(object, key, path)?
        .as_bool()
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是布尔值。")))
}

fn required_array<'a>(
    object: &'a JsonObject,
    key: &str,
    path: &str,
) -> Result<&'a [JsonValue], ParserIssue> {
    required_value(object, key, path)?
        .as_array()
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是数组。")))
}

fn required_object_value<'a>(
    object: &'a JsonObject,
    key: &str,
    path: &str,
) -> Result<&'a JsonObject, ParserIssue> {
    required_value(object, key, path)?
        .as_object()
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是对象。")))
}

fn require_raw_hash_field(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    let value = required_string(object, key, path)?;
    require_raw_hash_value(&value, &format!("{path}.{key}"))?;
    Ok(value)
}

fn require_raw_hash_value(value: &str, path: &str) -> Result<(), ParserIssue> {
    if !is_raw_sha256(value) {
        return Err(schema_invalid(path, "哈希必须是 64 位小写十六进制。"));
    }
    Ok(())
}

fn is_journal_string(value: &str) -> bool {
    value
        .bytes()
        .all(|byte| (0x21..=0x7e).contains(&byte) && byte != b'"' && byte != b'\\')
}

fn required_journal_string(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    let value = required_string(object, key, path)?;
    if !is_journal_string(&value) {
        return Err(schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 必须是可见 ASCII 且不得包含引号或反斜线。"),
        ));
    }
    Ok(value)
}

fn optional_journal_string_or_empty(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    match required_value(object, key, path)? {
        JsonValue::Null => Ok(String::new()),
        JsonValue::String(value) => {
            if !is_journal_string(value) {
                return Err(schema_invalid(
                    &format!("{path}.{key}"),
                    format!("{key} 必须是可见 ASCII 且不得包含引号或反斜线。"),
                ));
            }
            Ok(value.clone())
        }
        _ => Err(schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 必须是字符串或 null。"),
        )),
    }
}

fn optional_integer_text_or_empty(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    match required_value(object, key, path)? {
        JsonValue::Null => Ok(String::new()),
        JsonValue::Integer(value) => Ok(value.to_string()),
        _ => Err(schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 必须是整数或 null。"),
        )),
    }
}

fn optional_i64(object: &JsonObject, key: &str, path: &str) -> Result<Option<i64>, ParserIssue> {
    match required_value(object, key, path)? {
        JsonValue::Null => Ok(None),
        JsonValue::Integer(value) => Ok(Some(*value)),
        _ => Err(schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 必须是整数或 null。"),
        )),
    }
}

fn canonical_optional_long(
    writer: &mut CanonicalWriter,
    value: Option<i64>,
) -> Result<(), ParserIssue> {
    match value {
        Some(value) => {
            canonical_text(writer, "some")?;
            canonical_text(writer, &value.to_string())
        }
        None => canonical_text(writer, "none"),
    }
}

fn nullable_text_or_none(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    match required_value(object, key, path)? {
        JsonValue::Null => Ok("<none>".to_owned()),
        JsonValue::String(value) => Ok(value.clone()),
        _ => Err(schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 必须是字符串或 null。"),
        )),
    }
}

fn nullable_integer_or_none(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    match required_value(object, key, path)? {
        JsonValue::Null => Ok("<none>".to_owned()),
        JsonValue::Integer(value) => Ok(value.to_string()),
        _ => Err(schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 必须是整数或 null。"),
        )),
    }
}

fn utf16_len(value: &str) -> Result<u64, ParserIssue> {
    u64::try_from(value.encode_utf16().count())
        .map_err(|_| schema_invalid("$", "UTF-16 code-unit 数量超出 u64 范围。"))
}

fn schema_invalid(path: &str, message: impl Into<String>) -> ParserIssue {
    ParserIssue::rejection(LegacyIssueCode::SchemaInvalid, path, message)
}

fn unsupported(
    path: impl Into<String>,
    message: impl Into<String>,
    evidence: &[&str],
) -> ParserIssue {
    ParserIssue::rejection(LegacyIssueCode::Unsupported, path, message)
        .with_code_evidence(evidence.iter().copied())
}

fn compression_issue(path: &str, failure: DecompressionFailure) -> ParserIssue {
    match failure {
        DecompressionFailure::Invalid(message) => {
            ParserIssue::rejection(LegacyIssueCode::CompressionInvalid, path, message)
        }
        DecompressionFailure::ExpansionLimitExceeded => ParserIssue::rejection(
            LegacyIssueCode::LegacyExpansionLimitExceeded,
            path,
            "旧压缩格式展开超过 128 MiB 兼容保护阈值；该限制只用于旧 Deflate/LZ 格式安全还原，不是业务状态容量上限。",
        ),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_all_six_history_wrapper_versions() -> Result<(), String> {
        let cases: [(u32, Vec<&str>); 6] = [
            (1, vec![r#"{"synthetic":1}"#]),
            (2, vec![r#"{"synthetic":1}"#, r#"{"catalog":1}"#]),
            (
                3,
                vec![r#"{"synthetic":1}"#, r#"{"catalog":1}"#, r#"[{"quote":1}]"#],
            ),
            (
                4,
                vec![
                    r#"{"synthetic":1}"#,
                    r#"{"catalog":1}"#,
                    r#"[{"quote":1}]"#,
                    r#"{"fund_book":1}"#,
                ],
            ),
            (
                5,
                vec![
                    r#"{"synthetic":1}"#,
                    r#"{"catalog":1}"#,
                    r#"[{"quote":1}]"#,
                    r#"{"fund_runtime":1}"#,
                ],
            ),
            (
                6,
                vec![
                    r#"{"synthetic":1}"#,
                    r#"{"catalog":1}"#,
                    r#"[{"quote":1}]"#,
                    "none",
                    r#"{"dividend":1}"#,
                ],
            ),
        ];
        for (version, payloads) in cases {
            let wrapper = history_wrapper(version, &payloads);
            let outcome = parse_domain(LegacyDomain::History, &wrapper, "$.history");
            assert!(outcome.accepted(), "v{version}: {:?}", outcome.issues);
            assert_eq!(outcome.version, Some(version));
            assert_eq!(
                outcome.history_kind,
                Some(LegacyHistoryKind::RustLiveWrapper)
            );
        }
        Ok(())
    }

    #[test]
    fn accepts_explicit_history_placeholder_and_rejects_unknown_versions() {
        let placeholder = format!(
            "{{\"schema_version\":1,\"canonical_encoding_version\":1,\"domain\":\"history\",\"state_hash\":\"{}\"}}",
            hash_text("SXB_RUNTIME_DOMAIN_PLACEHOLDER_V1|history|1|1")
        );
        let outcome = parse_domain(LegacyDomain::History, &placeholder, "$.history");
        assert!(outcome.accepted(), "{:?}", outcome.issues);
        assert_eq!(outcome.history_kind, Some(LegacyHistoryKind::Placeholder));

        let unsupported = parse_domain(
            LegacyDomain::History,
            "SXB-RUST-LIVE-V7\npayload",
            "$.history",
        );
        assert!(unsupported
            .issues
            .iter()
            .any(|issue| issue.finding.code() == LegacyIssueCode::Unsupported));

        let stage_one =
            include_str!("../../../fixtures/statestore/history-legacy-v1.json").trim_end();
        let parsed_stage_one = parse_domain(LegacyDomain::History, stage_one, "$.history");
        assert!(parsed_stage_one.accepted(), "{:?}", parsed_stage_one.issues);
        assert_eq!(
            parsed_stage_one.history_kind,
            Some(LegacyHistoryKind::Stage1Evidence)
        );
        assert_eq!(parsed_stage_one.version, Some(1));

        let stage_two = parse_domain(
            LegacyDomain::History,
            r#"{"schema":"stage1.history.v2","payload":1}"#,
            "$.history",
        );
        assert!(stage_two
            .issues
            .iter()
            .any(|issue| issue.finding.code() == LegacyIssueCode::Unsupported));

        let owner_seven = parse_domain(
            LegacyDomain::History,
            r#"{"schema_version":7,"canonical_encoding_version":7,"generation_id":"0000000001","owner_kind":"RUST_AUTHORITY_LIVE_HISTORY_V1"}"#,
            "$.history",
        );
        assert!(owner_seven.issues.iter().any(|issue| {
            issue.finding.code() == LegacyIssueCode::Unsupported
                && !issue.finding.code_evidence().is_empty()
        }));
    }

    #[test]
    fn legacy_expansion_limit_maps_to_explicit_error_code() {
        let issue = compression_issue("$.payload", DecompressionFailure::ExpansionLimitExceeded);
        assert_eq!(
            issue.finding.code(),
            LegacyIssueCode::LegacyExpansionLimitExceeded
        );
        assert!(issue.finding.message().contains("不是业务状态容量上限"));
    }

    fn history_wrapper(version: u32, payloads: &[&str]) -> String {
        let mut segments = vec![format!("SXB-RUST-LIVE-V{version}")];
        for payload in payloads {
            segments.push(if *payload == "none" {
                "none".to_owned()
            } else {
                hash_text(payload)
            });
        }
        segments.extend(payloads.iter().map(|value| (*value).to_owned()));
        segments.join("\n")
    }
}
