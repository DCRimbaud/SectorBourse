//! 运行时日终计划的聚合无状态 ABI151。
//!
//! 职责：在 Rust 单源内判定基金 NAV 截止窗口、计算货币基金估值、选择并认证综合指数 NAV 来源，
//! 以及生成商品日终标记和到期结算计划。边界：不读取 live handle、游戏 API、存档或 Java 状态；
//! Java 只负责把宿主观察送入协议并转发 Rust 返回的命令计划。

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use sxb_funds::{COMPOSITE_INDEX_FUND_ID, MONEY_MARKET_FUND_ID};
use sxb_types::{MAX_PRICE_RAW, PRICE_SCALE};

const SCHEMA_VERSION: u32 = 1;
const KIND_STAGE5_FUND_NAV: &str = "STAGE5_FUND_NAV";
const KIND_STAGE5_FUND_IDENTITIES: &str = "STAGE5_FUND_IDENTITIES";
const KIND_COMMODITY_DAY_END: &str = "COMMODITY_DAY_END";
const FUND_TICKS_PER_DAY: i64 = 2;
const FUND_WINDOW_INTERVAL_TICKS: i64 = 14;
const FUND_NAV_CUTOFF_OFFSET_TICKS: i64 = 10;
const COMPOSITE_INDEX_ID: &str = "sxb-composite";
const MONEY_MARKET_POLICY_ID: &str = "money-market-v1";
const COMPOSITE_NAV_SOURCE_VERSION: &str = "sxb-composite-close-v1";
const MONEY_MARKET_NAV_SOURCE_VERSION: &str = "sxb-money-market-nav-v1";
const COMPOSITE_NAV_SOURCE_KIND: &str = "COMPOSITE_INDEX_CLOSE";
const MONEY_MARKET_NAV_SOURCE_KIND: &str = "MONEY_MARKET_VALUATION";
const MONEY_MARKET_BASE_NAV_RAW: i64 = PRICE_SCALE;
const MONEY_MARKET_ANNUAL_YIELD_PPM: i64 = 20_000;
const MONEY_MARKET_DAY_COUNT: i64 = 365;

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct RuntimeDayEndRequest {
    pub(super) schema_version: u32,
    pub(super) kind: String,
    #[serde(default)]
    pub(super) service_tick: i64,
    #[serde(default)]
    pub(super) service_day: i64,
    #[serde(default)]
    pub(super) expected_generation: String,
    #[serde(default)]
    pub(super) expected_day: i64,
    #[serde(default)]
    pub(super) expected_tick: i64,
    #[serde(default)]
    pub(super) has_composite_levels: bool,
    #[serde(default)]
    pub(super) composite_levels: CompositeLevels,
    #[serde(default)]
    pub(super) previous_day: i64,
    #[serde(default)]
    pub(super) current_day: i64,
    #[serde(default)]
    pub(super) commodity_positions: Vec<CommodityPosition>,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CompositeLevels {
    #[serde(default)]
    pub(super) catalog_state_hash: String,
    #[serde(default)]
    pub(super) observation_generation: String,
    #[serde(default)]
    pub(super) observation_day: i64,
    #[serde(default)]
    pub(super) observation_tick: i64,
    #[serde(default)]
    pub(super) game_day: i64,
    #[serde(default)]
    pub(super) indices: Vec<CompositeIndex>,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CompositeIndex {
    #[serde(default)]
    pub(super) index_id: String,
    #[serde(default)]
    pub(super) kind: String,
    #[serde(default)]
    pub(super) status: String,
    #[serde(default)]
    pub(super) has_level_raw: bool,
    #[serde(default)]
    pub(super) level_raw: i64,
    #[serde(default)]
    pub(super) missing_component_ids: Vec<String>,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CommodityPosition {
    #[serde(default)]
    pub(super) contract_instrument_id: String,
    #[serde(default)]
    pub(super) quantity_units: i64,
    #[serde(default)]
    pub(super) expiry_game_day: i64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CompositePublication {
    pub(super) fund_id: String,
    pub(super) nav_raw: i64,
    pub(super) source_kind: String,
    pub(super) source_index_id: String,
    pub(super) certified_snapshot_id: String,
    pub(super) source_version: String,
    pub(super) cutoff_tick: i64,
    pub(super) published_tick: i64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct MoneyMarketPublication {
    pub(super) fund_id: String,
    pub(super) nav_raw: i64,
    pub(super) valuation_id: String,
    pub(super) policy_id: String,
    pub(super) source_kind: String,
    pub(super) source_version: String,
    pub(super) cutoff_tick: i64,
    pub(super) published_tick: i64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ExpiryRequest {
    pub(super) contract_instrument_id: String,
    pub(super) request_id: String,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct RuntimeDayEndResponse {
    pub(super) schema_version: u32,
    pub(super) status: &'static str,
    pub(super) diagnostic_code: Option<&'static str>,
    pub(super) requires_composite_levels: bool,
    pub(super) has_composite_publication: bool,
    pub(super) composite_publication: CompositePublication,
    pub(super) has_money_market_publication: bool,
    pub(super) money_market_publication: MoneyMarketPublication,
    pub(super) mark_contract_ids: Vec<String>,
    pub(super) expiry_requests: Vec<ExpiryRequest>,
    pub(super) composite_index_id: String,
    pub(super) money_market_policy_id: String,
    pub(super) composite_fund_id: String,
    pub(super) money_market_fund_id: String,
}

impl RuntimeDayEndResponse {
    fn projected() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            requires_composite_levels: false,
            has_composite_publication: false,
            composite_publication: CompositePublication::default(),
            has_money_market_publication: false,
            money_market_publication: MoneyMarketPublication::default(),
            mark_contract_ids: Vec::new(),
            expiry_requests: Vec::new(),
            composite_index_id: COMPOSITE_INDEX_ID.to_owned(),
            money_market_policy_id: MONEY_MARKET_POLICY_ID.to_owned(),
            composite_fund_id: COMPOSITE_INDEX_FUND_ID.to_owned(),
            money_market_fund_id: MONEY_MARKET_FUND_ID.to_owned(),
        }
    }

    fn invalid(diagnostic_code: &'static str) -> Self {
        let mut response = Self::projected();
        response.status = "INVALID_INPUT";
        response.diagnostic_code = Some(diagnostic_code);
        response
    }
}

pub(crate) fn project_typed(request: RuntimeDayEndRequest) -> RuntimeDayEndResponse {
    if request.schema_version != SCHEMA_VERSION {
        return RuntimeDayEndResponse::invalid("SXB-RUNTIME-DAY-END-REQUEST");
    }
    match request.kind.as_str() {
        KIND_STAGE5_FUND_IDENTITIES => RuntimeDayEndResponse::projected(),
        KIND_STAGE5_FUND_NAV => {
            project_stage5_fund_nav(&request).unwrap_or_else(RuntimeDayEndResponse::invalid)
        }
        KIND_COMMODITY_DAY_END => {
            project_commodity_day_end(&request).unwrap_or_else(RuntimeDayEndResponse::invalid)
        }
        _ => RuntimeDayEndResponse::invalid("SXB-RUNTIME-DAY-END-KIND"),
    }
}

fn project_stage5_fund_nav(
    request: &RuntimeDayEndRequest,
) -> Result<RuntimeDayEndResponse, &'static str> {
    let mut response = RuntimeDayEndResponse::projected();
    if request.service_tick < 0
        || request.service_day < 0
        || request.service_tick / FUND_TICKS_PER_DAY != request.service_day
        || !is_fund_nav_cutoff_tick(request.service_tick)
    {
        return Ok(response);
    }
    if !request.has_composite_levels {
        response.requires_composite_levels = true;
        return Ok(response);
    }
    let generation = require_text(&request.expected_generation)?;
    if request.expected_day < 0 || request.expected_tick < 0 {
        return Err("SXB-RUNTIME-DAY-END-FUND");
    }
    let levels = &request.composite_levels;
    if levels.observation_generation != generation
        || levels.observation_day != request.expected_day
        || levels.observation_tick != request.expected_tick
        || levels.game_day != request.expected_day
    {
        return Err("SXB-RUNTIME-DAY-END-FUND");
    }
    let catalog_state_hash = require_text(&levels.catalog_state_hash)?;
    let mut selected: Option<&CompositeIndex> = None;
    for candidate in &levels.indices {
        if candidate.index_id == COMPOSITE_INDEX_ID {
            if selected.is_some() {
                return Err("SXB-RUNTIME-DAY-END-FUND");
            }
            selected = Some(candidate);
        }
    }
    let Some(selected) = selected else {
        return Err("SXB-RUNTIME-DAY-END-FUND");
    };
    if selected.kind != "COMPOSITE"
        || selected.status != "AVAILABLE"
        || !selected.has_level_raw
        || selected.level_raw <= 0
        || selected.level_raw > MAX_PRICE_RAW
        || !selected.missing_component_ids.is_empty()
    {
        return Err("SXB-RUNTIME-DAY-END-FUND");
    }
    let money_market_nav = money_market_nav_raw(request.service_day)?;
    response.has_composite_publication = true;
    response.composite_publication = CompositePublication {
        fund_id: COMPOSITE_INDEX_FUND_ID.to_owned(),
        nav_raw: selected.level_raw,
        source_kind: COMPOSITE_NAV_SOURCE_KIND.to_owned(),
        source_index_id: COMPOSITE_INDEX_ID.to_owned(),
        certified_snapshot_id: format!(
            "composite-close-v1-d{}-t{}-{}",
            request.expected_day, request.service_tick, catalog_state_hash
        ),
        source_version: COMPOSITE_NAV_SOURCE_VERSION.to_owned(),
        cutoff_tick: request.service_tick,
        published_tick: request.service_tick,
    };
    response.has_money_market_publication = true;
    response.money_market_publication = MoneyMarketPublication {
        fund_id: MONEY_MARKET_FUND_ID.to_owned(),
        nav_raw: money_market_nav,
        valuation_id: format!(
            "{}-d{}-t{}-n{}",
            MONEY_MARKET_POLICY_ID, request.service_day, request.service_tick, money_market_nav
        ),
        policy_id: MONEY_MARKET_POLICY_ID.to_owned(),
        source_kind: MONEY_MARKET_NAV_SOURCE_KIND.to_owned(),
        source_version: MONEY_MARKET_NAV_SOURCE_VERSION.to_owned(),
        cutoff_tick: request.service_tick,
        published_tick: request.service_tick,
    };
    Ok(response)
}

fn project_commodity_day_end(
    request: &RuntimeDayEndRequest,
) -> Result<RuntimeDayEndResponse, &'static str> {
    let mut response = RuntimeDayEndResponse::projected();
    if request.current_day < 0 {
        return Err("SXB-RUNTIME-DAY-END-COMMODITY");
    }
    if request.current_day <= request.previous_day {
        return Ok(response);
    }
    let generation = require_text(&request.expected_generation)?;
    let mut mark_ids = BTreeSet::new();
    let mut expiry_ids = BTreeSet::new();
    for position in &request.commodity_positions {
        if position.quantity_units <= 0 {
            continue;
        }
        let contract_id = require_text(&position.contract_instrument_id)?;
        mark_ids.insert(contract_id.to_owned());
        if position.expiry_game_day <= request.current_day {
            expiry_ids.insert(contract_id.to_owned());
        }
    }
    response.mark_contract_ids = mark_ids.into_iter().collect();
    response.expiry_requests = expiry_ids
        .into_iter()
        .map(|contract_instrument_id| ExpiryRequest {
            request_id: format!(
                "sxb-ce-{}-{}-{}",
                generation, request.current_day, contract_instrument_id
            ),
            contract_instrument_id,
        })
        .collect();
    Ok(response)
}

fn is_fund_nav_cutoff_tick(service_tick: i64) -> bool {
    service_tick >= FUND_NAV_CUTOFF_OFFSET_TICKS
        && service_tick
            .checked_sub(FUND_NAV_CUTOFF_OFFSET_TICKS)
            .and_then(|delta| delta.checked_rem(FUND_WINDOW_INTERVAL_TICKS))
            == Some(0)
}

fn money_market_nav_raw(service_day: i64) -> Result<i64, &'static str> {
    if service_day < 0 {
        return Err("SXB-RUNTIME-DAY-END-FUND");
    }
    let numerator = i128::from(MONEY_MARKET_BASE_NAV_RAW)
        .checked_mul(i128::from(MONEY_MARKET_ANNUAL_YIELD_PPM))
        .and_then(|value| value.checked_mul(i128::from(service_day)))
        .ok_or("SXB-RUNTIME-DAY-END-FUND")?;
    let denominator = 1_000_000_i128
        .checked_mul(i128::from(MONEY_MARKET_DAY_COUNT))
        .ok_or("SXB-RUNTIME-DAY-END-FUND")?;
    let accrued = i64::try_from(
        numerator
            .checked_div(denominator)
            .ok_or("SXB-RUNTIME-DAY-END-FUND")?,
    )
    .map_err(|_| "SXB-RUNTIME-DAY-END-FUND")?;
    let nav = MONEY_MARKET_BASE_NAV_RAW
        .checked_add(accrued)
        .ok_or("SXB-RUNTIME-DAY-END-FUND")?;
    if nav <= 0 || nav > MAX_PRICE_RAW {
        return Err("SXB-RUNTIME-DAY-END-FUND");
    }
    Ok(nav)
}

fn require_text(value: &str) -> Result<&str, &'static str> {
    let trimmed = value.trim();
    if trimmed.is_empty() {
        Err("SXB-RUNTIME-DAY-END-REQUEST")
    } else {
        Ok(trimmed)
    }
}

// @sxb-wire-bindings-begin live_runtime_day_end.rs
#[path = "wire_generated/live_runtime_day_end.rs"]
mod _sxb_wire_generated_live_runtime_day_end;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_day_end::*;
// @sxb-wire-bindings-end live_runtime_day_end.rs

#[cfg(test)]
mod tests {
    use super::{
        invoke_op_151, money_market_nav_raw, project_typed, CommodityPosition, CompositeIndex,
        CompositeLevels, RuntimeDayEndRequest, SCHEMA_VERSION,
    };
    use sxb_protocol::generated::sxb::protocol as wire;

    fn fund_request() -> RuntimeDayEndRequest {
        RuntimeDayEndRequest {
            schema_version: SCHEMA_VERSION,
            kind: "STAGE5_FUND_NAV".to_owned(),
            service_tick: 10,
            service_day: 5,
            expected_generation: "0000000001".to_owned(),
            expected_day: 5,
            expected_tick: 0,
            has_composite_levels: true,
            composite_levels: CompositeLevels {
                catalog_state_hash: "catalog-hash".to_owned(),
                observation_generation: "0000000001".to_owned(),
                observation_day: 5,
                observation_tick: 0,
                game_day: 5,
                indices: vec![CompositeIndex {
                    index_id: "sxb-composite".to_owned(),
                    kind: "COMPOSITE".to_owned(),
                    status: "AVAILABLE".to_owned(),
                    has_level_raw: true,
                    level_raw: 123_456,
                    missing_component_ids: Vec::new(),
                }],
            },
            previous_day: 0,
            current_day: 0,
            commodity_positions: Vec::new(),
        }
    }

    #[test]
    fn money_market_nav_uses_stage5_linear_yield_rule() {
        assert_eq!(money_market_nav_raw(0), Ok(10_000));
        assert_eq!(money_market_nav_raw(365), Ok(10_200));
        assert!(money_market_nav_raw(-1).is_err());
    }

    #[test]
    fn stage5_fund_identities_are_single_sourced() {
        let mut request = fund_request();
        request.kind = "STAGE5_FUND_IDENTITIES".to_owned();
        let response = project_typed(request);
        assert_eq!(response.status, "PROJECTED");
        assert_eq!(response.composite_index_id, "sxb-composite");
        assert_eq!(response.money_market_policy_id, "money-market-v1");
        assert_eq!(response.composite_fund_id, "fund-composite-index-v1");
        assert_eq!(response.money_market_fund_id, "fund-money-market-v1");
        assert!(!response.has_composite_publication);
        assert!(!response.has_money_market_publication);
    }

    #[test]
    fn typed_wire_dispatch_requires_stateless_handle_and_encodes_identities() {
        let mut request = wire::SxbOp151ProjectRuntimeDayEndRequestV1T::default();
        request.schema_version = SCHEMA_VERSION;
        request.kind = Some("STAGE5_FUND_IDENTITIES".to_owned());
        request.expected_generation = Some("0000000001".to_owned());
        let mut levels = wire::SxbDayEndCompositeLevelsV1T::default();
        levels.catalog_state_hash = Some(String::new());
        levels.observation_generation = Some(String::new());
        levels.indices = Some(Vec::new());
        request.composite_levels = Some(Box::new(levels));
        request.commodity_positions = Some(Vec::new());

        assert!(invoke_op_151(1, &request).is_err());
        let (status, diagnostic_code, diagnostic, result) =
            invoke_op_151(0, &request).expect("typed ABI151 dispatch");
        assert_eq!(status, wire::LiveStatus::PROJECTED);
        assert!(diagnostic_code.is_none());
        assert!(diagnostic.is_none());
        assert_eq!(result.composite_index_id.as_deref(), Some("sxb-composite"));
        assert_eq!(
            result.money_market_policy_id.as_deref(),
            Some("money-market-v1")
        );
        assert_eq!(
            result.composite_fund_id.as_deref(),
            Some("fund-composite-index-v1")
        );
        assert_eq!(
            result.money_market_fund_id.as_deref(),
            Some("fund-money-market-v1")
        );
    }

    #[test]
    fn fund_schedule_requires_levels_then_projects_both_publications() {
        let mut request = fund_request();
        request.has_composite_levels = false;
        let due = project_typed(request.clone());
        assert_eq!(due.status, "PROJECTED");
        assert!(due.requires_composite_levels);
        assert!(!due.has_composite_publication);
        assert!(!due.has_money_market_publication);

        request.has_composite_levels = true;
        let projected = project_typed(request);
        assert!(projected.has_composite_publication);
        assert_eq!(
            projected.composite_publication.fund_id,
            "fund-composite-index-v1"
        );
        assert_eq!(projected.composite_publication.nav_raw, 123_456);
        assert_eq!(
            projected.composite_publication.source_kind,
            "COMPOSITE_INDEX_CLOSE"
        );
        assert_eq!(projected.composite_publication.cutoff_tick, 10);
        assert_eq!(projected.composite_publication.published_tick, 10);
        assert_eq!(
            projected.composite_publication.certified_snapshot_id,
            "composite-close-v1-d5-t10-catalog-hash"
        );
        assert!(projected.has_money_market_publication);
        assert_eq!(
            projected.money_market_publication.fund_id,
            "fund-money-market-v1"
        );
        assert_eq!(projected.money_market_publication.nav_raw, 10_002);
        assert_eq!(
            projected.money_market_publication.source_kind,
            "MONEY_MARKET_VALUATION"
        );
        assert_eq!(projected.money_market_publication.cutoff_tick, 10);
        assert_eq!(projected.money_market_publication.published_tick, 10);
        assert_eq!(
            projected.money_market_publication.valuation_id,
            "money-market-v1-d5-t10-n10002"
        );
    }

    #[test]
    fn commodity_day_end_selects_long_marks_and_expiring_requests() {
        let request = RuntimeDayEndRequest {
            schema_version: SCHEMA_VERSION,
            kind: "COMMODITY_DAY_END".to_owned(),
            service_tick: 0,
            service_day: 0,
            expected_generation: "0000000001".to_owned(),
            expected_day: 0,
            expected_tick: 0,
            has_composite_levels: false,
            composite_levels: CompositeLevels::default(),
            previous_day: 4,
            current_day: 5,
            commodity_positions: vec![
                CommodityPosition {
                    contract_instrument_id: "commodity:b".to_owned(),
                    quantity_units: 3,
                    expiry_game_day: 5,
                },
                CommodityPosition {
                    contract_instrument_id: "commodity:a".to_owned(),
                    quantity_units: 2,
                    expiry_game_day: 8,
                },
                CommodityPosition {
                    contract_instrument_id: "commodity:short".to_owned(),
                    quantity_units: -1,
                    expiry_game_day: 5,
                },
            ],
        };
        let projected = project_typed(request);
        assert_eq!(
            projected.mark_contract_ids,
            vec!["commodity:a".to_owned(), "commodity:b".to_owned()]
        );
        assert_eq!(projected.expiry_requests.len(), 1);
        assert_eq!(
            projected.expiry_requests[0].contract_instrument_id,
            "commodity:b"
        );
        assert_eq!(
            projected.expiry_requests[0].request_id,
            "sxb-ce-0000000001-5-commodity:b"
        );
    }
}
