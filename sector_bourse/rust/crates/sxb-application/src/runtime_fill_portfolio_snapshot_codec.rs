//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/runtime_fill_portfolio_snapshot_codec.rs
//! Crate：sxb-application
//!
//! 职责：
//!   编解码多标的成交组合 MARKET 载荷，并兼容旧版单标的成交快照载荷。
//!
//! 边界与不变量：
//!   只处理内存 JSON，不写 StateStore、不访问 JNI、游戏或存档。
//!
//! 已知风险：
//!   旧版兼容分支必须继续验证规范编码和组合哈希，不能静默放宽新格式约束。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::runtime_fill_snapshot_codec::{
    decode as decode_fill_snapshot, encode as encode_fill_snapshot,
};
use crate::{ApplicationError, ApplicationErrorCode, RuntimeFillPortfolioSnapshotV1};
use serde::Deserialize;
use serde_json::value::RawValue;
use std::collections::BTreeMap;

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;
const MAX_CANONICAL_CHARS: usize = 128 * 1024 * 1024;

/// 把一个完整成交组合编码为规范 JSON。
pub fn encode(snapshot: &RuntimeFillPortfolioSnapshotV1) -> Result<String, ApplicationError> {
    let mut result = String::new();
    result.push('{');
    result.push_str("\"schema_version\":1,");
    result.push_str("\"canonical_encoding_version\":1,");
    result.push_str("\"primary_instrument_id\":");
    result.push_str(&json_string(snapshot.primary_instrument_id())?);
    result.push_str(",\"markets\":[");
    for (index, (instrument_id, fills)) in snapshot.markets().iter().enumerate() {
        if index > 0 {
            result.push(',');
        }
        result.push_str("{\"instrument_id\":");
        result.push_str(&json_string(instrument_id)?);
        result.push_str(",\"fills\":");
        result.push_str(&encode_fill_snapshot(fills)?);
        result.push('}');
    }
    result.push_str("],\"portfolio_hash\":");
    result.push_str(&json_string(snapshot.state_hash())?);
    result.push('}');
    if result.len() > MAX_CANONICAL_CHARS {
        return Err(failure(
            "fill portfolio snapshot exceeds the character limit",
        ));
    }
    Ok(result)
}

/// 解码并验证一份精确规范成交组合。
pub fn decode(source: &str) -> Result<RuntimeFillPortfolioSnapshotV1, ApplicationError> {
    if source.len() > MAX_CANONICAL_CHARS {
        return Err(failure(
            "fill portfolio snapshot exceeds the character limit",
        ));
    }
    let dto: PortfolioDto = serde_json::from_str(source)
        .map_err(|error| failure(format!("fill portfolio JSON decoding failed: {error}")))?;
    if dto.schema_version != SCHEMA_VERSION {
        return Err(failure("schema_version mismatch"));
    }
    if dto.canonical_encoding_version != CANONICAL_ENCODING_VERSION {
        return Err(failure("canonical_encoding_version mismatch"));
    }
    if dto.markets.is_empty() {
        return Err(failure("markets must not be empty"));
    }
    let mut markets = BTreeMap::new();
    for market in dto.markets {
        let fills = decode_fill_snapshot(market.fills.get())?;
        if markets.insert(market.instrument_id, fills).is_some() {
            return Err(failure("fill portfolio contains a duplicate instrument"));
        }
    }
    let portfolio = RuntimeFillPortfolioSnapshotV1::new(dto.primary_instrument_id, markets)?;
    if dto.portfolio_hash != portfolio.state_hash() {
        return Err(failure("portfolio_hash mismatch"));
    }
    if encode(&portfolio)? != source {
        return Err(failure("fill portfolio snapshot is not canonical"));
    }
    Ok(portfolio)
}

/// 编码规范 StateStore MARKET 载荷。
pub fn encode_market_part(
    snapshot: &RuntimeFillPortfolioSnapshotV1,
) -> Result<String, ApplicationError> {
    encode(snapshot)
}

/// 解码新版组合 MARKET 载荷和旧版单对象成交快照载荷。
pub fn decode_market_part(
    source: &str,
) -> Result<RuntimeFillPortfolioSnapshotV1, ApplicationError> {
    let value: serde_json::Value = serde_json::from_str(source)
        .map_err(|error| failure(format!("MARKET part JSON decoding failed: {error}")))?;
    let has_markets = value
        .as_object()
        .and_then(|object| object.get("markets"))
        .is_some();
    if has_markets {
        return decode(source);
    }
    let fills = decode_fill_snapshot(source)?;
    let instrument_id = fills
        .market_history()
        .first()
        .ok_or_else(|| failure("legacy fill snapshot history is empty"))?
        .snapshot()
        .instrument_id()
        .to_owned();
    RuntimeFillPortfolioSnapshotV1::new(
        instrument_id.clone(),
        BTreeMap::from([(instrument_id, fills)]),
    )
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PortfolioDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    primary_instrument_id: String,
    markets: Vec<PortfolioMarketDto>,
    portfolio_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PortfolioMarketDto {
    instrument_id: String,
    fills: Box<RawValue>,
}

fn json_string(value: &str) -> Result<String, ApplicationError> {
    serde_json::to_string(value)
        .map_err(|error| failure(format!("fill portfolio JSON text encoding failed: {error}")))
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::Fill, message)
}
