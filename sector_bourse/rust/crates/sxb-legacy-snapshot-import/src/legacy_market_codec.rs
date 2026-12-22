//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_market_codec.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   只读还原旧 MARKET v2-v5 的事务引用、路径差量、sealed 分区、紧凑封装与裸单市场快照；
//!   无上下文载荷映射到当前强类型模型，非空参与者上下文保存在隔离的 legacy-only sidecar。
//!
//! 边界与不变量：
//!   v2/v4 裸单市场必须包装为单 lane portfolio；v5 sealed 分区必须引用同代账本并保持完整规范编码。
//!
//! 已知风险：
//!   非空旧参与者上下文只保存在隔离的 legacy-only sidecar，不进入当前生产成交状态模型。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use crate::json::{parse_object, JsonValue};
use crate::legacy_fill_snapshot::{
    decode_legacy_fill_snapshot_object, LegacyFillSnapshotV1, LegacyParticipantFillPortfolioV1,
};
use crate::legacy_json::{
    collapse_transaction_references, decode_delta_history, encode_delta_history, exact_keys,
    expand_compact_envelope, expand_transaction_references, required_array, required_array_mut,
    required_i64, required_object, required_string, set_integer, LegacyLedgerIndex,
};
use crate::legacy_sealed_market_codec::{
    decode_sealed_market_portfolio_v1, LegacySealedMarketPortfolioV1, SealedMarketCodecError,
};
use std::collections::BTreeMap;
use sxb_application::{encode_runtime_fill_portfolio_snapshot, RuntimeFillPortfolioSnapshotV1};
use sxb_types::GenerationId;

const FILL_SNAPSHOT_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state_hash",
    "impact_policy",
    "market_history",
    "journal_records",
    "state_hash",
];
const PORTFOLIO_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "primary_instrument_id",
    "markets",
    "portfolio_hash",
];

#[derive(Debug)]
pub(crate) enum DecodedMarket {
    Full {
        portfolio: RuntimeFillPortfolioSnapshotV1,
        normalized_output: String,
    },
    ParticipantContextFull {
        portfolio: LegacyParticipantFillPortfolioV1,
        normalized_output: String,
    },
    Sealed {
        portfolio: LegacySealedMarketPortfolioV1,
        normalized_output: String,
    },
}

#[derive(Debug)]
pub(crate) enum MarketCodecError {
    Invalid(String),
}

impl From<String> for MarketCodecError {
    fn from(value: String) -> Self {
        Self::Invalid(value)
    }
}

impl From<sxb_application::ApplicationError> for MarketCodecError {
    fn from(value: sxb_application::ApplicationError) -> Self {
        Self::Invalid(value.to_string())
    }
}

impl From<SealedMarketCodecError> for MarketCodecError {
    fn from(value: SealedMarketCodecError) -> Self {
        match value {
            SealedMarketCodecError::Invalid(message) => Self::Invalid(message),
        }
    }
}

struct DecodedFill {
    snapshot: LegacyFillSnapshotV1,
    canonical_referenced: String,
}

pub(crate) fn decode_market(
    source: &str,
    version: u32,
    expected_generation: GenerationId,
    ledger: &LegacyLedgerIndex,
) -> Result<DecodedMarket, MarketCodecError> {
    let source_object =
        parse_object(source).map_err(|error| format!("MARKET JSON decoding failed: {error}"))?;
    let has_payload = source_object.contains_key("payload");
    let has_markets = source_object.contains_key("markets");
    let decoded = match version {
        2 if !has_markets && !has_payload => decode_single_market(source, 2, ledger)?,
        2 => decode_expanded_market(source, 2, ledger)?,
        3 => {
            let expanded = expand_compact_envelope(source, 3, 2, "portfolio_hash")?;
            let decoded = decode_expanded_market(&expanded, 2, ledger)?;
            rewrap_compact_full(decoded, &expanded, source, 3)?
        }
        4 if has_payload => {
            let expanded = expand_compact_envelope(source, 4, 4, "portfolio_hash")?;
            let decoded = decode_expanded_market(&expanded, 4, ledger)?;
            rewrap_compact_full(decoded, &expanded, source, 4)?
        }
        4 if !has_markets => decode_single_market(source, 4, ledger)?,
        4 => decode_expanded_market(source, 4, ledger)?,
        5 if has_payload => {
            let expanded = expand_compact_envelope(source, 5, 5, "portfolio_hash")?;
            let portfolio = decode_sealed_market_portfolio_v1(&expanded, ledger)?;
            verify_outer_hash(source, portfolio.state_hash())?;
            DecodedMarket::Sealed {
                portfolio,
                normalized_output: source.to_owned(),
            }
        }
        5 if !has_markets => {
            return Err(MarketCodecError::Invalid(
                "MARKET v5 requires a sealed portfolio".to_owned(),
            ));
        }
        5 => {
            let portfolio = decode_sealed_market_portfolio_v1(source, ledger)?;
            DecodedMarket::Sealed {
                portfolio,
                normalized_output: source.to_owned(),
            }
        }
        _ => {
            return Err(MarketCodecError::Invalid(format!(
                "unsupported MARKET codec version {version}"
            )));
        }
    };
    let generation = match &decoded {
        DecodedMarket::Full { portfolio, .. } => portfolio.generation_id(),
        DecodedMarket::ParticipantContextFull { portfolio, .. } => portfolio.base().generation_id(),
        DecodedMarket::Sealed { portfolio, .. } => portfolio.generation_id(),
    };
    if generation != expected_generation.to_string() {
        return Err(MarketCodecError::Invalid(
            "MARKET generation differs from active root generation".to_owned(),
        ));
    }
    Ok(decoded)
}

fn rewrap_compact_full(
    decoded: DecodedMarket,
    expanded: &str,
    source: &str,
    outer_version: u32,
) -> Result<DecodedMarket, MarketCodecError> {
    match decoded {
        DecodedMarket::Full {
            portfolio,
            normalized_output,
        } => {
            if normalized_output != expanded {
                return Err(MarketCodecError::Invalid(format!(
                    "compact MARKET v{outer_version} expanded payload is not canonical"
                )));
            }
            verify_outer_hash(source, portfolio.state_hash())?;
            Ok(DecodedMarket::Full {
                portfolio,
                normalized_output: source.to_owned(),
            })
        }
        DecodedMarket::ParticipantContextFull {
            portfolio,
            normalized_output,
        } => {
            if normalized_output != expanded {
                return Err(MarketCodecError::Invalid(format!(
                    "compact MARKET v{outer_version} expanded payload is not canonical"
                )));
            }
            verify_outer_hash(source, portfolio.state_hash())?;
            Ok(DecodedMarket::ParticipantContextFull {
                portfolio,
                normalized_output: source.to_owned(),
            })
        }
        DecodedMarket::Sealed { .. } => Err(MarketCodecError::Invalid(format!(
            "compact MARKET v{outer_version} expanded payload is not a full portfolio"
        ))),
    }
}

fn decode_single_market(
    source: &str,
    version: u32,
    ledger: &LegacyLedgerIndex,
) -> Result<DecodedMarket, MarketCodecError> {
    let decoded_fill = decode_fill_snapshot(source, version, ledger)?;
    let instrument_id = decoded_fill
        .snapshot
        .base()
        .market_history()
        .first()
        .ok_or_else(|| {
            MarketCodecError::Invalid("legacy MARKET market_history must not be empty".to_owned())
        })?
        .snapshot()
        .instrument_id()
        .to_owned();
    if decoded_fill.snapshot.has_participant_contexts() {
        let portfolio = LegacyParticipantFillPortfolioV1::new(
            instrument_id.clone(),
            BTreeMap::from([(instrument_id, decoded_fill.snapshot)]),
        )?;
        let normalized_output = portfolio.encode_v1_json()?;
        return Ok(DecodedMarket::ParticipantContextFull {
            portfolio,
            normalized_output,
        });
    }
    let portfolio = RuntimeFillPortfolioSnapshotV1::new(
        instrument_id.clone(),
        BTreeMap::from([(instrument_id, decoded_fill.snapshot.base().clone())]),
    )?;
    let normalized_output = encode_runtime_fill_portfolio_snapshot(&portfolio)?;
    Ok(DecodedMarket::Full {
        portfolio,
        normalized_output,
    })
}

fn verify_outer_hash(source: &str, expected: &str) -> Result<(), String> {
    let object = parse_object(source)
        .map_err(|error| format!("compact MARKET outer JSON decode failed: {error}"))?;
    if required_string(&object, "portfolio_hash")? != expected {
        return Err("compact MARKET outer portfolio_hash mismatch".to_owned());
    }
    Ok(())
}

fn decode_expanded_market(
    source: &str,
    version: u32,
    ledger: &LegacyLedgerIndex,
) -> Result<DecodedMarket, MarketCodecError> {
    let object = parse_object(source)
        .map_err(|error| format!("MARKET portfolio JSON decoding failed: {error}"))?;
    exact_keys(&object, PORTFOLIO_KEYS)?;
    if required_i64(&object, "schema_version")? != 1
        || required_i64(&object, "canonical_encoding_version")? != i64::from(version)
    {
        return Err(MarketCodecError::Invalid(
            "MARKET portfolio schema or encoding version mismatch".to_owned(),
        ));
    }
    let primary_instrument_id = required_string(&object, "primary_instrument_id")?.to_owned();
    let markets = required_array(&object, "markets")?;
    if markets.is_empty() {
        return Err(MarketCodecError::Invalid(
            "MARKET portfolio markets must not be empty".to_owned(),
        ));
    }
    let mut decoded_markets = BTreeMap::new();
    for value in markets {
        let market = value
            .as_object()
            .ok_or_else(|| MarketCodecError::Invalid("MARKET lane must be an object".to_owned()))?;
        exact_keys(market, &["instrument_id", "fills"])?;
        let instrument_id = required_string(market, "instrument_id")?.to_owned();
        let fills_object = required_object(market, "fills")?;
        let decoded_fill = decode_fill_snapshot(&fills_object.to_json_text(), version, ledger)?;
        if decoded_markets
            .insert(
                instrument_id,
                DecodedFill {
                    snapshot: decoded_fill.snapshot,
                    canonical_referenced: decoded_fill.canonical_referenced,
                },
            )
            .is_some()
        {
            return Err(MarketCodecError::Invalid(
                "MARKET portfolio contains a duplicate instrument".to_owned(),
            ));
        }
    }
    let has_participant_contexts = decoded_markets
        .values()
        .any(|fill| fill.snapshot.has_participant_contexts());
    let (base_portfolio, legacy_portfolio, canonical_v1) = if has_participant_contexts {
        let legacy_markets = decoded_markets
            .iter()
            .map(|(instrument, fill)| (instrument.clone(), fill.snapshot.clone()))
            .collect();
        let portfolio =
            LegacyParticipantFillPortfolioV1::new(primary_instrument_id, legacy_markets)?;
        if required_string(&object, "portfolio_hash")? != portfolio.state_hash() {
            return Err(MarketCodecError::Invalid(
                "MARKET portfolio_hash mismatch".to_owned(),
            ));
        }
        let canonical_v1 = portfolio.encode_v1_json()?;
        (None, Some(portfolio), canonical_v1)
    } else {
        let typed_markets = decoded_markets
            .iter()
            .map(|(instrument, fill)| (instrument.clone(), fill.snapshot.base().clone()))
            .collect();
        let portfolio = RuntimeFillPortfolioSnapshotV1::new(primary_instrument_id, typed_markets)?;
        if required_string(&object, "portfolio_hash")? != portfolio.state_hash() {
            return Err(MarketCodecError::Invalid(
                "MARKET portfolio_hash mismatch".to_owned(),
            ));
        }
        let canonical_v1 = encode_runtime_fill_portfolio_snapshot(&portfolio)?;
        (Some(portfolio), None, canonical_v1)
    };
    let mut expected_object = parse_object(&canonical_v1)
        .map_err(|error| format!("canonical MARKET v1 JSON decode failed: {error}"))?;
    set_integer(
        &mut expected_object,
        "canonical_encoding_version",
        i64::from(version),
    )?;
    for value in required_array_mut(&mut expected_object, "markets")? {
        let market = value.as_object_mut().ok_or_else(|| {
            MarketCodecError::Invalid("canonical MARKET lane is invalid".to_owned())
        })?;
        let instrument_id = required_string(market, "instrument_id")?.to_owned();
        let decoded = decoded_markets.get(&instrument_id).ok_or_else(|| {
            MarketCodecError::Invalid(format!("canonical MARKET lane {instrument_id} is missing"))
        })?;
        let fills_object = parse_object(&decoded.canonical_referenced).map_err(|error| {
            format!("canonical referenced fill snapshot JSON decode failed: {error}")
        })?;
        market.insert("fills", JsonValue::Object(fills_object));
    }
    let normalized_output = JsonValue::Object(expected_object).to_json_text();
    if normalized_output != source {
        return Err(MarketCodecError::Invalid(
            "MARKET portfolio is not exact canonical JSON".to_owned(),
        ));
    }
    if let Some(portfolio) = base_portfolio {
        Ok(DecodedMarket::Full {
            portfolio,
            normalized_output,
        })
    } else if let Some(portfolio) = legacy_portfolio {
        Ok(DecodedMarket::ParticipantContextFull {
            portfolio,
            normalized_output,
        })
    } else {
        Err(MarketCodecError::Invalid(
            "MARKET decoded portfolio variant is missing".to_owned(),
        ))
    }
}

fn decode_fill_snapshot(
    source: &str,
    version: u32,
    ledger: &LegacyLedgerIndex,
) -> Result<DecodedFill, MarketCodecError> {
    let object = parse_object(source)
        .map_err(|error| format!("fill snapshot JSON decoding failed: {error}"))?;
    exact_keys(&object, FILL_SNAPSHOT_KEYS)?;
    if required_i64(&object, "schema_version")? != 1
        || required_i64(&object, "canonical_encoding_version")? != i64::from(version)
    {
        return Err(MarketCodecError::Invalid(
            "fill snapshot schema or encoding version mismatch".to_owned(),
        ));
    }
    let mut expanded = object;
    if version == 4 {
        let history =
            decode_delta_history(expanded.get("market_history").ok_or_else(|| {
                MarketCodecError::Invalid("market_history is missing".to_owned())
            })?)?;
        expanded.insert("market_history", JsonValue::Array(history));
    }
    expand_transaction_references(
        required_array_mut(&mut expanded, "journal_records")?,
        ledger,
    )?;
    set_integer(&mut expanded, "canonical_encoding_version", 1)?;
    let snapshot =
        decode_legacy_fill_snapshot_object(expanded).map_err(MarketCodecError::Invalid)?;
    let canonical_v1 = snapshot
        .encode_v1_json()
        .map_err(MarketCodecError::Invalid)?;
    let mut expected = parse_object(&canonical_v1)
        .map_err(|error| format!("canonical fill snapshot JSON decode failed: {error}"))?;
    set_integer(
        &mut expected,
        "canonical_encoding_version",
        i64::from(version),
    )?;
    if version == 4 {
        let full_history = required_array(&expected, "market_history")?.to_vec();
        let delta_history = encode_delta_history(&full_history)?;
        expected.insert("market_history", delta_history);
    }
    collapse_transaction_references(
        required_array_mut(&mut expected, "journal_records")?,
        ledger,
    )?;
    let canonical_referenced = JsonValue::Object(expected).to_json_text();
    if canonical_referenced != source {
        return Err(MarketCodecError::Invalid(
            "fill snapshot is not exact canonical referenced JSON".to_owned(),
        ));
    }
    Ok(DecodedFill {
        snapshot,
        canonical_referenced,
    })
}
