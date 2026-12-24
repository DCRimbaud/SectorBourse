//! runtime 组件身份与单/多 lane 组合摘要的无状态 ABI113。
//!
//! 职责：严格重建全部完整市场状态并重算哈希，调用 `sxb-application` 派生组件身份和组合摘要。
//! 边界：不读取 live handle、游戏 API、存档或其他可写状态，不返回任何 Java 侧计算公式。
//! 失败语义：未知字段、空市场、空组件列表、主工具缺失、策略或市场哈希不一致均返回稳定诊断。
//! 最近修改：2026-12-20。

use crate::live_runtime_market_lane_transition::MarketStateRequest;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_application::{
    derive_runtime_identity_v1, recovered_portfolio_composition_hash_v1,
    MarketRuntimeConfigurationV1, RuntimeCompositionErrorV1, RuntimeCompositionMarketV1,
};
use sxb_market::FillImpactTransitionPolicyV1;
use sxb_orders::OrderReservationPolicyV1;
use sxb_types::{Money, RateBps, RatePpm};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-RUNTIME-COMPOSITION-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-RUNTIME-COMPOSITION-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-RUNTIME-COMPOSITION-SERIALIZE";

type Diagnostic = &'static str;
type ApiResult<T> = Result<T, Diagnostic>;

#[derive(Deserialize, Serialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum RequestJson {
    DeriveIdentity {
        runtime_id: String,
        generation_id: String,
        markets: BTreeMap<String, MarketStateRequest>,
        #[serde(default)]
        participant_context_hashes: BTreeMap<String, String>,
        impact_policy: ImpactPolicyRequest,
        reservation_policy: ReservationPolicyRequest,
        configuration: MarketRuntimeConfigurationRequest,
    },
    RecoveredPortfolio {
        runtime_id: String,
        generation_id: String,
        primary_instrument_id: String,
        initial_markets: BTreeMap<String, MarketStateRequest>,
        #[serde(default)]
        participant_context_hashes: BTreeMap<String, String>,
        impact_policy: ImpactPolicyRequest,
        reservation_policy: ReservationPolicyRequest,
        component_ids: Vec<String>,
    },
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ImpactPolicyRequest {
    pressure_retention_ppm: i64,
    pressure_per_turnover_bps: i64,
    player_pressure_cap_bps: i64,
    regime_pressure_target_bps: i64,
    math_algorithm_version: String,
    policy_hash: String,
}

impl ImpactPolicyRequest {
    fn into_domain(self) -> ApiResult<FillImpactTransitionPolicyV1> {
        FillImpactTransitionPolicyV1::with_declared_hash(
            RatePpm::from_unit_interval(self.pressure_retention_ppm)
                .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?,
            RateBps::from_minor_units(self.pressure_per_turnover_bps)
                .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?,
            RateBps::from_minor_units(self.player_pressure_cap_bps)
                .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?,
            RateBps::from_minor_units(self.regime_pressure_target_bps)
                .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?,
            self.math_algorithm_version,
            self.policy_hash,
        )
        .map_err(|_| RuntimeCompositionErrorV1::HashMismatch.diagnostic_code())
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReservationPolicyRequest {
    policy_id: String,
    price_buffer_bps: i64,
    impact_buffer_bps: i64,
    fee_rate_bps: i64,
    minimum_fee_minor_units: i64,
    policy_hash: String,
}

impl ReservationPolicyRequest {
    fn into_domain(self) -> ApiResult<OrderReservationPolicyV1> {
        let policy = OrderReservationPolicyV1::new(
            self.policy_id,
            RateBps::from_minor_units(self.price_buffer_bps)
                .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?,
            RateBps::from_minor_units(self.impact_buffer_bps)
                .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?,
            RateBps::from_minor_units(self.fee_rate_bps)
                .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?,
            Money::from_minor_units(self.minimum_fee_minor_units),
        )
        .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?;
        if policy.policy_hash() != self.policy_hash {
            return Err(RuntimeCompositionErrorV1::HashMismatch.diagnostic_code());
        }
        Ok(policy)
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketRuntimeConfigurationRequest {
    primary_instrument_id: String,
    multi_instrument_enabled: bool,
    maximum_instrument_count: u32,
    synchronized_clock_required: bool,
    dynamic_instrument_registration_enabled: bool,
    configuration_hash: String,
}

impl MarketRuntimeConfigurationRequest {
    fn into_domain(self) -> ApiResult<MarketRuntimeConfigurationV1> {
        MarketRuntimeConfigurationV1::with_declared_hash(
            self.primary_instrument_id,
            self.multi_instrument_enabled,
            self.maximum_instrument_count,
            self.synchronized_clock_required,
            self.dynamic_instrument_registration_enabled,
            self.configuration_hash,
        )
        .map_err(RuntimeCompositionErrorV1::diagnostic_code)
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ComponentJson {
    component_name: String,
    component_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    components: Option<Vec<ComponentJson>>,
    composition_hash: Option<String>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn derived(identity: sxb_application::RuntimeCompositionIdentityV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "DERIVED",
            components: Some(
                identity
                    .components
                    .into_iter()
                    .map(|component| ComponentJson {
                        component_name: component.component_name,
                        component_id: component.component_id,
                    })
                    .collect(),
            ),
            composition_hash: Some(identity.composition_hash),
            diagnostic_code: None,
        }
    }

    fn recovered(composition_hash: String) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "RECOVERED",
            components: None,
            composition_hash: Some(composition_hash),
            diagnostic_code: None,
        }
    }

    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            components: None,
            composition_hash: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn evaluate_typed(request: RequestJson) -> Response {
    let serialize = |value: Response| value;
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: RequestJson = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: RequestJson) -> ApiResult<Response> {
    match request {
        RequestJson::DeriveIdentity {
            runtime_id,
            generation_id,
            markets,
            participant_context_hashes,
            impact_policy,
            reservation_policy,
            configuration,
        } => {
            let impact_policy = impact_policy.into_domain()?;
            let reservation_policy = reservation_policy.into_domain()?;
            let configuration = configuration.into_domain()?;
            let markets = decode_markets(markets, participant_context_hashes)?;
            derive_runtime_identity_v1(
                &runtime_id,
                &generation_id,
                &markets,
                &impact_policy,
                &reservation_policy,
                &configuration,
            )
            .map(Response::derived)
            .map_err(RuntimeCompositionErrorV1::diagnostic_code)
        }
        RequestJson::RecoveredPortfolio {
            runtime_id,
            generation_id,
            primary_instrument_id,
            initial_markets,
            participant_context_hashes,
            impact_policy,
            reservation_policy,
            component_ids,
        } => {
            let impact_policy = impact_policy.into_domain()?;
            let reservation_policy = reservation_policy.into_domain()?;
            let markets = decode_markets(initial_markets, participant_context_hashes)?;
            recovered_portfolio_composition_hash_v1(
                &runtime_id,
                &generation_id,
                &primary_instrument_id,
                &markets,
                &impact_policy,
                &reservation_policy,
                &component_ids,
            )
            .map(Response::recovered)
            .map_err(RuntimeCompositionErrorV1::diagnostic_code)
        }
    }
}

fn decode_markets(
    raw: BTreeMap<String, MarketStateRequest>,
    mut participant_context_hashes: BTreeMap<String, String>,
) -> ApiResult<BTreeMap<String, RuntimeCompositionMarketV1>> {
    let mut decoded = BTreeMap::new();
    for (instrument_id, request) in raw {
        let state = request
            .into_domain()
            .map_err(|_| RuntimeCompositionErrorV1::InvalidInput.diagnostic_code())?;
        let context_hash = participant_context_hashes.remove(&instrument_id);
        let market = RuntimeCompositionMarketV1::new(state, context_hash)
            .map_err(RuntimeCompositionErrorV1::diagnostic_code)?;
        decoded.insert(instrument_id, market);
    }
    if !participant_context_hashes.is_empty() {
        return Err(RuntimeCompositionErrorV1::InvalidInput.diagnostic_code());
    }
    Ok(decoded)
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"components\":null,\"compositionHash\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_runtime_composition_identity.rs
#[path = "wire_generated/live_runtime_runtime_composition_identity.rs"]
mod _sxb_wire_generated_live_runtime_runtime_composition_identity;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_runtime_composition_identity::*;
// @sxb-wire-bindings-end live_runtime_runtime_composition_identity.rs

#[cfg(test)]
mod tests {
    use super::{
        evaluate_json, ImpactPolicyRequest, MarketRuntimeConfigurationRequest, RequestJson,
        ReservationPolicyRequest,
    };
    use crate::live_runtime_market_lane_transition::MarketStateRequest;
    use serde_json::{json, Value};
    use std::collections::BTreeMap;
    use sxb_market::{
        FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
        LiquidityDayState, LiquiditySnapshot,
    };
    use sxb_types::{Price, Quantity, RateBps, RatePpm};

    const GENERATION: &str = "0000000001";
    const HASH_A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const HASH_B: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const HASH_C: &str = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    const HASH_D: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    const HASH_E: &str = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
    const HASH_F: &str = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn state(
        instrument_id: &str,
    ) -> Result<FillStagedCommitMarketStateV1, Box<dyn std::error::Error>> {
        let impact = ImpactState::new(
            1,
            1,
            instrument_id.to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            None,
            None,
            0,
            0,
            "market-math-v1".to_owned(),
            1,
        )?;
        let budgets = vec![Quantity::from_units(100)?; 4];
        let cumulative = vec![
            Quantity::from_units(100)?,
            Quantity::from_units(200)?,
            Quantity::from_units(300)?,
            Quantity::from_units(400)?,
        ];
        let day = LiquidityDayState::new(
            1,
            1,
            instrument_id.to_owned(),
            7,
            GENERATION.to_owned(),
            1,
            HASH_C.to_owned(),
            "participant-open".to_owned(),
            HASH_F.to_owned(),
            Quantity::from_units(400)?,
            4,
            1,
            HASH_D.to_owned(),
            cumulative,
            budgets,
            HASH_E.to_owned(),
            RatePpm::from_unit_interval(1_000_000)?,
            Quantity::from_units(400)?,
            Quantity::from_units(0)?,
            vec![Quantity::from_units(0)?; 4],
            0,
            0,
            1,
        )?;
        let snapshot = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            0,
            7,
            GENERATION.to_owned(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_500)?,
            Price::from_raw(100_500)?,
            RateBps::from_minor_units(1_000_000)?,
            RateBps::from_minor_units(1_000_000)?,
            Quantity::from_units(1)?,
            Quantity::from_units(400)?,
            day.tick_budget()[0],
            Quantity::from_units(400)?,
            Quantity::from_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            1,
            impact.impact_state_hash().to_owned(),
            1,
            HASH_C.to_owned(),
            HASH_B.to_owned(),
            "participant-open".to_owned(),
            HASH_F.to_owned(),
            "participant-liquidity".to_owned(),
            HASH_A.to_owned(),
            1,
        )?;
        Ok(FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            day,
            impact,
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            Price::from_raw(100_000)?,
        )?)
    }

    fn impact_policy_request() -> ImpactPolicyRequest {
        ImpactPolicyRequest {
            pressure_retention_ppm: 1_000_000,
            pressure_per_turnover_bps: 20,
            player_pressure_cap_bps: 100,
            regime_pressure_target_bps: 0,
            math_algorithm_version: "market-math-v1".to_owned(),
            policy_hash: "eef7ce9e05243b996ef4553099644f5b2594b9ae3e2ff4fdfe7d2ad07352ed2f"
                .to_owned(),
        }
    }

    fn reservation_policy_request() -> ReservationPolicyRequest {
        ReservationPolicyRequest {
            policy_id: "runtime-reservation-v1".to_owned(),
            price_buffer_bps: 0,
            impact_buffer_bps: 0,
            fee_rate_bps: 0,
            minimum_fee_minor_units: 0,
            policy_hash: "a844f9373e28e1f1cc7593eded6601bef690a124ea4c6857672aadf1178797cb"
                .to_owned(),
        }
    }

    fn configuration_request(primary: &str, maximum: u32) -> MarketRuntimeConfigurationRequest {
        let configuration = sxb_application::MarketRuntimeConfigurationV1::new(
            primary.to_owned(),
            true,
            maximum,
            true,
            false,
        )
        .expect("configuration");
        MarketRuntimeConfigurationRequest {
            primary_instrument_id: primary.to_owned(),
            multi_instrument_enabled: true,
            maximum_instrument_count: maximum,
            synchronized_clock_required: true,
            dynamic_instrument_registration_enabled: false,
            configuration_hash: configuration.configuration_hash().to_owned(),
        }
    }

    fn market_requests(
        ids: &[&str],
    ) -> Result<BTreeMap<String, MarketStateRequest>, Box<dyn std::error::Error>> {
        let mut markets = BTreeMap::new();
        for id in ids {
            markets.insert(id.to_string(), MarketStateRequest::from_domain(&state(id)?));
        }
        Ok(markets)
    }

    fn derive_request(runtime_id: &str, ids: &[&str], primary: &str, maximum: u32) -> String {
        serde_json::to_string(&RequestJson::DeriveIdentity {
            runtime_id: runtime_id.to_owned(),
            generation_id: GENERATION.to_owned(),
            markets: market_requests(ids).expect("markets"),
            participant_context_hashes: BTreeMap::new(),
            impact_policy: impact_policy_request(),
            reservation_policy: reservation_policy_request(),
            configuration: configuration_request(primary, maximum),
        })
        .expect("request")
    }

    #[test]
    fn single_and_multi_lane_hashes_match_frozen_vectors() -> Result<(), Box<dyn std::error::Error>>
    {
        let single = parse(&evaluate_json(&derive_request(
            "runtime-vector-single",
            &["equity:a"],
            "equity:a",
            256,
        )));
        assert_eq!(single["status"], "DERIVED");
        assert_eq!(
            single["compositionHash"],
            "11b54d7e07550acd6daffce82f1c0bff2cb75f4880560b6aeadeb96954865681"
        );
        assert_eq!(
            single["components"].as_array().expect("components").len(),
            12
        );
        assert_eq!(single["components"][0]["componentName"], "LEDGER");
        assert_eq!(
            single["components"][0]["componentId"],
            "runtime-vector-single/LEDGER"
        );

        let multi = parse(&evaluate_json(&derive_request(
            "runtime-vector-multi",
            &["equity:b", "equity:a"],
            "equity:a",
            2,
        )));
        assert_eq!(multi["status"], "DERIVED");
        assert_eq!(
            multi["compositionHash"],
            "a0e6e1fea662a46d06a35680f8cd517c1d285d8f5ed16bdce22edcfeae38fb39"
        );
        Ok(())
    }

    #[test]
    fn out_of_order_lanes_recover_the_same_composition_hash(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let a = serde_json::to_string(&MarketStateRequest::from_domain(&state("equity:a")?))?;
        let b = serde_json::to_string(&MarketStateRequest::from_domain(&state("equity:b")?))?;
        let impact = serde_json::to_string(&impact_policy_request())?;
        let reservation = serde_json::to_string(&reservation_policy_request())?;
        let configuration = serde_json::to_string(&configuration_request("equity:a", 2))?;
        let reversed = format!(
            "{{\"operation\":\"DERIVE_IDENTITY\",\"runtimeId\":\"runtime-vector-multi\",\"generationId\":\"{GENERATION}\",\"markets\":{{\"equity:b\":{b},\"equity:a\":{a}}},\"participantContextHashes\":{{}},\"impactPolicy\":{impact},\"reservationPolicy\":{reservation},\"configuration\":{configuration}}}"
        );
        let response = parse(&evaluate_json(&reversed));
        assert_eq!(response["status"], "DERIVED");
        assert_eq!(
            response["compositionHash"],
            "a0e6e1fea662a46d06a35680f8cd517c1d285d8f5ed16bdce22edcfeae38fb39"
        );

        let component_ids = sxb_application::RUNTIME_COMPONENT_NAMES_V1
            .iter()
            .map(|name| format!("runtime-vector-multi/{name}"))
            .collect::<Vec<_>>();
        let recovered = serde_json::to_string(&RequestJson::RecoveredPortfolio {
            runtime_id: "runtime-vector-multi".to_owned(),
            generation_id: GENERATION.to_owned(),
            primary_instrument_id: "equity:a".to_owned(),
            initial_markets: market_requests(&["equity:b", "equity:a"])?,
            participant_context_hashes: BTreeMap::new(),
            impact_policy: impact_policy_request(),
            reservation_policy: reservation_policy_request(),
            component_ids,
        })?;
        let recovered_response = parse(&evaluate_json(&recovered));
        assert_eq!(recovered_response["status"], "RECOVERED");
        assert_eq!(
            recovered_response["compositionHash"],
            "a0e6e1fea662a46d06a35680f8cd517c1d285d8f5ed16bdce22edcfeae38fb39"
        );
        assert_eq!(recovered_response["components"], Value::Null);
        Ok(())
    }

    #[test]
    fn rejects_missing_primary_empty_components_and_mismatched_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let missing_primary = parse(&evaluate_json(&derive_request(
            "runtime-vector-single",
            &["equity:a"],
            "equity:missing",
            1,
        )));
        assert_eq!(missing_primary["status"], "INVALID_INPUT");
        assert_eq!(
            missing_primary["diagnosticCode"],
            "SXB-RUNTIME-COMPOSITION-INPUT"
        );

        let empty_components = serde_json::to_string(&RequestJson::RecoveredPortfolio {
            runtime_id: "runtime-vector-single".to_owned(),
            generation_id: GENERATION.to_owned(),
            primary_instrument_id: "equity:a".to_owned(),
            initial_markets: market_requests(&["equity:a"])?,
            participant_context_hashes: BTreeMap::new(),
            impact_policy: impact_policy_request(),
            reservation_policy: reservation_policy_request(),
            component_ids: Vec::new(),
        })?;
        let empty_response = parse(&evaluate_json(&empty_components));
        assert_eq!(empty_response["status"], "INVALID_INPUT");
        assert_eq!(empty_response["compositionHash"], Value::Null);

        let missing_recovered_primary = serde_json::to_string(&RequestJson::RecoveredPortfolio {
            runtime_id: "runtime-vector-single".to_owned(),
            generation_id: GENERATION.to_owned(),
            primary_instrument_id: "equity:missing".to_owned(),
            initial_markets: market_requests(&["equity:a"])?,
            participant_context_hashes: BTreeMap::new(),
            impact_policy: impact_policy_request(),
            reservation_policy: reservation_policy_request(),
            component_ids: vec!["runtime-vector-single/LEDGER".to_owned()],
        })?;
        let missing_recovered_response = parse(&evaluate_json(&missing_recovered_primary));
        assert_eq!(missing_recovered_response["status"], "INVALID_INPUT");
        assert_eq!(
            missing_recovered_response["diagnosticCode"],
            "SXB-RUNTIME-COMPOSITION-INPUT"
        );

        let mut mismatched: Value = serde_json::from_str(&derive_request(
            "runtime-vector-single",
            &["equity:a"],
            "equity:a",
            256,
        ))?;
        mismatched["markets"]["equity:a"]["snapshot"]["snapshotHash"] =
            Value::String(HASH_D.to_owned());
        let hash_response = parse(&evaluate_json(&mismatched.to_string()));
        assert_eq!(hash_response["status"], "INVALID_INPUT");
        assert_eq!(
            hash_response["diagnosticCode"],
            "SXB-RUNTIME-COMPOSITION-INPUT"
        );

        let mut mutated_field: Value = serde_json::from_str(&derive_request(
            "runtime-vector-single",
            &["equity:a"],
            "equity:a",
            256,
        ))?;
        mutated_field["markets"]["equity:a"]["snapshot"]["cleanMarkRaw"] = json!(100_001);
        let mutated_response = parse(&evaluate_json(&mutated_field.to_string()));
        assert_eq!(mutated_response["status"], "INVALID_INPUT");
        assert_eq!(mutated_response["components"], Value::Null);

        let mut mismatched_configuration: Value = serde_json::from_str(&derive_request(
            "runtime-vector-single",
            &["equity:a"],
            "equity:a",
            256,
        ))?;
        mismatched_configuration["configuration"]["configurationHash"] =
            Value::String(HASH_D.to_owned());
        let configuration_response = parse(&evaluate_json(&mismatched_configuration.to_string()));
        assert_eq!(configuration_response["status"], "INVALID_INPUT");
        assert_eq!(
            configuration_response["diagnosticCode"],
            "SXB-RUNTIME-COMPOSITION-HASH"
        );
        Ok(())
    }
}
