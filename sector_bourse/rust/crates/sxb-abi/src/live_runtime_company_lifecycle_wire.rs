//! 职责：在 Rust 权威公司生命周期值与 ABI 使用的 camelCase typed JSON 对象之间做唯一映射。
//! 边界与不变量：wire 携带状态、事件、批次记录及各自规范哈希；输入先经领域构造器重建，再核对
//! 哈希、字段闭包和规范顺序。覆盖率单位为 ppm，经济流量代理与资产代理为各自原始单位。
//! 失败语义：未知字段、类型错误、版本不符、篡改哈希、非规范顺序或闭包缺口均整体拒绝；
//! 本模块不产生持久化规范 JSON，也不允许 Java 重排、重算哈希或补字段。
//!
//! 最近修改：2026-12-21。

use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::Value;
use std::collections::BTreeMap;
use sxb_corporate::{
    CompanyAggregationKindV1, CompanyCatalogOriginV1, CompanyIdentityV1,
    CompanyLifecycleBatchRecordV1, CompanyLifecycleBlockerV1, CompanyLifecycleEventV1,
    CompanyLifecycleReasonCodeV1, CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility,
    CompanyObservationBatchV1, CompanyScanStatus, HistoryMaturity, InstrumentLifecycle,
    MarketExistence, ObservationQuality, OwnershipReview,
};
use sxb_types::RatePpm;

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct CompanyLifecycleSnapshotWireV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    environment_generation: i64,
    states: Vec<CompanyLifecycleStateWireV1>,
    events: Vec<CompanyLifecycleEventWireV1>,
    batches: Vec<CompanyLifecycleBatchRecordWireV1>,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct CompanyLifecycleStateWireV1 {
    identity: CompanyIdentityWireV1,
    market_existence: MarketExistence,
    observation_quality: ObservationQuality,
    history_maturity: HistoryMaturity,
    ownership_review: OwnershipReview,
    instrument_lifecycle: InstrumentLifecycle,
    listed: bool,
    lifecycle_version: u64,
    valid_observation_windows: u32,
    consecutive_complete_present_scans: u32,
    consecutive_complete_missing_scans: u32,
    consecutive_rebirth_scans: u32,
    consecutive_ownership_stable_scans: u32,
    consecutive_below_delist_scans: u32,
    last_valid_observation_game_day: i64,
    last_source_observation_hash: Option<String>,
    market_fingerprint_set_hash: String,
    ownership_evidence_hash: String,
    coverage_ppm: i64,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    mobile_economic_flow_proxy: u64,
    mobile_asset_proxy: u64,
    covered_market_ids: Vec<String>,
    market_observations: Vec<CompanyMarketObservationWireV1>,
    missing_market_ids: Vec<String>,
    blockers: Vec<CompanyLifecycleBlockerV1>,
    policy_hash: String,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyIdentityWireV1 {
    company_id: String,
    aggregation_kind: CompanyAggregationKindV1,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: u64,
    display_name_key: String,
    catalog_origin: Option<CompanyCatalogOriginWireV1>,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyCatalogOriginWireV1 {
    source_mod_id: String,
    category_id: String,
    profile_id: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyMarketObservationWireV1 {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Option<String>,
    ownership: CompanyMarketOwnership,
    visibility: CompanyMarketVisibility,
    normalized_sector: String,
    sector_classified: bool,
    coverage_ppm: i64,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    readable: bool,
    active_economy: bool,
    market_generation: u64,
    replacement_evidence: bool,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyLifecycleEventWireV1 {
    event_id: String,
    idempotency_key: String,
    company_id: String,
    before_state: Option<CompanyLifecycleStateWireV1>,
    after_state: CompanyLifecycleStateWireV1,
    game_day: u64,
    source_observation_hash: String,
    reason_code: CompanyLifecycleReasonCodeV1,
    policy_hash: String,
    event_hash: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyLifecycleBatchRecordWireV1 {
    batch: CompanyObservationBatchWireV1,
    policy_hash: String,
    event_ids: Vec<String>,
    batch_hash: String,
    record_hash: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyObservationBatchWireV1 {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: u64,
    game_day: u64,
    scan_status: CompanyScanStatus,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: u64,
    source_observation_hash: String,
    observations: Vec<CompanyMarketObservationWireV1>,
    deletion_evidence_market_ids: Vec<String>,
}

impl From<&CompanyLifecycleSnapshotV1> for CompanyLifecycleSnapshotWireV1 {
    fn from(value: &CompanyLifecycleSnapshotV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            canonical_encoding_version: CANONICAL_ENCODING_VERSION,
            environment_generation: value.environment_generation(),
            states: value
                .states()
                .iter()
                .map(CompanyLifecycleStateWireV1::from)
                .collect(),
            events: value
                .events()
                .iter()
                .map(CompanyLifecycleEventWireV1::from)
                .collect(),
            batches: value
                .batches()
                .iter()
                .map(CompanyLifecycleBatchRecordWireV1::from)
                .collect(),
            state_hash: value.state_hash().to_owned(),
        }
    }
}

impl From<&CompanyIdentityV1> for CompanyIdentityWireV1 {
    fn from(value: &CompanyIdentityV1) -> Self {
        Self {
            company_id: value.company_id().to_owned(),
            aggregation_kind: value.aggregation_kind(),
            faction_id: value.faction_id().to_owned(),
            normalized_sector: value.normalized_sector().to_owned(),
            independent_market_id: value.independent_market_id().map(str::to_owned),
            generation: value.generation(),
            display_name_key: value.display_name_key().to_owned(),
            catalog_origin: value.catalog_origin().map(CompanyCatalogOriginWireV1::from),
        }
    }
}

impl From<&CompanyCatalogOriginV1> for CompanyCatalogOriginWireV1 {
    fn from(value: &CompanyCatalogOriginV1) -> Self {
        Self {
            source_mod_id: value.source_mod_id().to_owned(),
            category_id: value.category_id().to_owned(),
            profile_id: value.profile_id().to_owned(),
        }
    }
}

impl From<&CompanyMarketObservationV1> for CompanyMarketObservationWireV1 {
    fn from(value: &CompanyMarketObservationV1) -> Self {
        Self {
            market_id: value.market_id().to_owned(),
            market_instance_id: value.market_instance_id().to_owned(),
            market_fingerprint_hash: value.market_fingerprint_hash().to_owned(),
            owner_faction_id: value.owner_faction_id().map(str::to_owned),
            ownership: value.ownership(),
            visibility: value.visibility(),
            normalized_sector: value.normalized_sector().to_owned(),
            sector_classified: value.sector_classified(),
            coverage_ppm: value.coverage().ppm(),
            economic_flow_proxy: value.economic_flow_proxy(),
            asset_proxy: value.asset_proxy(),
            readable: value.readable(),
            active_economy: value.active_economy(),
            market_generation: value.market_generation(),
            replacement_evidence: value.replacement_evidence(),
        }
    }
}

impl From<&CompanyLifecycleStateV1> for CompanyLifecycleStateWireV1 {
    fn from(value: &CompanyLifecycleStateV1) -> Self {
        Self {
            identity: CompanyIdentityWireV1::from(value.identity()),
            market_existence: value.market_existence(),
            observation_quality: value.observation_quality(),
            history_maturity: value.history_maturity(),
            ownership_review: value.ownership_review(),
            instrument_lifecycle: value.instrument_lifecycle(),
            listed: value.listed(),
            lifecycle_version: value.lifecycle_version(),
            valid_observation_windows: value.valid_observation_windows(),
            consecutive_complete_present_scans: value.consecutive_complete_present_scans(),
            consecutive_complete_missing_scans: value.consecutive_complete_missing_scans(),
            consecutive_rebirth_scans: value.consecutive_rebirth_scans(),
            consecutive_ownership_stable_scans: value.consecutive_ownership_stable_scans(),
            consecutive_below_delist_scans: value.consecutive_below_delist_scans(),
            last_valid_observation_game_day: value.last_valid_observation_game_day(),
            last_source_observation_hash: value.last_source_observation_hash().map(str::to_owned),
            market_fingerprint_set_hash: value.market_fingerprint_set_hash().to_owned(),
            ownership_evidence_hash: value.ownership_evidence_hash().to_owned(),
            coverage_ppm: value.coverage().ppm(),
            economic_flow_proxy: value.economic_flow_proxy(),
            asset_proxy: value.asset_proxy(),
            mobile_economic_flow_proxy: value.mobile_economic_flow_proxy(),
            mobile_asset_proxy: value.mobile_asset_proxy(),
            covered_market_ids: value.covered_market_ids().to_vec(),
            market_observations: value
                .market_observations()
                .iter()
                .map(CompanyMarketObservationWireV1::from)
                .collect(),
            missing_market_ids: value.missing_market_ids().to_vec(),
            blockers: value.blockers().to_vec(),
            policy_hash: value.policy_hash().to_owned(),
            state_hash: value.state_hash().to_owned(),
        }
    }
}

impl From<&CompanyLifecycleEventV1> for CompanyLifecycleEventWireV1 {
    fn from(value: &CompanyLifecycleEventV1) -> Self {
        Self {
            event_id: value.event_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            company_id: value.company_id().to_owned(),
            before_state: value.before_state().map(CompanyLifecycleStateWireV1::from),
            after_state: CompanyLifecycleStateWireV1::from(value.after_state()),
            game_day: value.game_day(),
            source_observation_hash: value.source_observation_hash().to_owned(),
            reason_code: value.reason_code(),
            policy_hash: value.policy_hash().to_owned(),
            event_hash: value.event_hash().to_owned(),
        }
    }
}

impl From<&CompanyObservationBatchV1> for CompanyObservationBatchWireV1 {
    fn from(value: &CompanyObservationBatchV1) -> Self {
        Self {
            scan_id: value.scan_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            capture_sequence: value.capture_sequence(),
            game_day: value.game_day(),
            scan_status: value.scan_status(),
            adapter_enabled: value.adapter_enabled(),
            baseline_ready: value.baseline_ready(),
            environment_generation: value.environment_generation(),
            source_observation_hash: value.source_observation_hash().to_owned(),
            observations: value
                .source_observations_for_persistence()
                .iter()
                .map(CompanyMarketObservationWireV1::from)
                .collect(),
            deletion_evidence_market_ids: value.deletion_evidence_market_ids().to_vec(),
        }
    }
}

impl From<&CompanyLifecycleBatchRecordV1> for CompanyLifecycleBatchRecordWireV1 {
    fn from(value: &CompanyLifecycleBatchRecordV1) -> Self {
        Self {
            batch: CompanyObservationBatchWireV1::from(value.batch()),
            policy_hash: value.policy_hash().to_owned(),
            event_ids: value
                .events()
                .iter()
                .map(|event| event.event_id().to_owned())
                .collect(),
            batch_hash: value.batch_hash().to_owned(),
            record_hash: value.record_hash().to_owned(),
        }
    }
}

impl CompanyLifecycleSnapshotWireV1 {
    pub(crate) fn try_into_domain(&self) -> Result<CompanyLifecycleSnapshotV1, String> {
        if self.schema_version != SCHEMA_VERSION {
            return Err("company lifecycle wire schemaVersion mismatch".to_owned());
        }
        if self.canonical_encoding_version != CANONICAL_ENCODING_VERSION {
            return Err("company lifecycle wire canonicalEncodingVersion mismatch".to_owned());
        }

        let states = self
            .states
            .iter()
            .map(CompanyLifecycleStateWireV1::try_into_domain)
            .collect::<Result<Vec<_>, _>>()?;
        let events = self
            .events
            .iter()
            .map(CompanyLifecycleEventWireV1::try_into_domain)
            .collect::<Result<Vec<_>, _>>()?;
        let mut events_by_id = BTreeMap::new();
        for event in &events {
            if events_by_id
                .insert(event.event_id().to_owned(), event.clone())
                .is_some()
            {
                return Err("company lifecycle wire has duplicate event IDs".to_owned());
            }
        }
        let batches = self
            .batches
            .iter()
            .map(|record| record.try_into_domain(&events_by_id))
            .collect::<Result<Vec<_>, _>>()?;
        let snapshot =
            CompanyLifecycleSnapshotV1::new(states, events, batches, self.environment_generation)
                .map_err(|error| error.to_string())?;
        if snapshot.state_hash() != self.state_hash {
            return Err("company lifecycle wire snapshot stateHash mismatch".to_owned());
        }
        if CompanyLifecycleSnapshotWireV1::from(&snapshot) != *self {
            return Err(
                "company lifecycle wire is not in canonical order or closed shape".to_owned(),
            );
        }
        Ok(snapshot)
    }
}

impl CompanyLifecycleStateWireV1 {
    fn try_into_domain(&self) -> Result<CompanyLifecycleStateV1, String> {
        let identity = self.identity.try_into_domain()?;
        let covered_market_ids = self.covered_market_ids.clone();
        let market_observations = self
            .market_observations
            .iter()
            .map(CompanyMarketObservationWireV1::try_into_domain)
            .collect::<Result<Vec<_>, _>>()?;
        let state = CompanyLifecycleStateV1::new(
            identity,
            self.market_existence,
            self.observation_quality,
            self.history_maturity,
            self.ownership_review,
            self.instrument_lifecycle,
            self.listed,
            self.lifecycle_version,
            self.valid_observation_windows,
            self.consecutive_complete_present_scans,
            self.consecutive_complete_missing_scans,
            self.consecutive_rebirth_scans,
            self.consecutive_ownership_stable_scans,
            self.consecutive_below_delist_scans,
            self.last_valid_observation_game_day,
            self.last_source_observation_hash.clone(),
            self.market_fingerprint_set_hash.clone(),
            self.ownership_evidence_hash.clone(),
            RatePpm::from_unit_interval(self.coverage_ppm).map_err(|error| error.to_string())?,
            self.economic_flow_proxy,
            self.asset_proxy,
            covered_market_ids,
            market_observations,
            self.missing_market_ids.clone(),
            self.blockers.clone(),
            self.policy_hash.clone(),
        )
        .map_err(|error| error.to_string())?;
        if state.state_hash() != self.state_hash {
            return Err("company lifecycle wire stateHash mismatch".to_owned());
        }
        Ok(state)
    }
}

impl CompanyIdentityWireV1 {
    fn try_into_domain(&self) -> Result<CompanyIdentityV1, String> {
        let identity = match self.catalog_origin.as_ref() {
            Some(origin) => CompanyIdentityV1::from_catalog(
                CompanyCatalogOriginV1::new(
                    origin.source_mod_id.clone(),
                    self.faction_id.clone(),
                    origin.category_id.clone(),
                    origin.profile_id.clone(),
                )
                .map_err(|error| error.to_string())?,
                self.normalized_sector.clone(),
                self.generation,
                self.display_name_key.clone(),
            )
            .map_err(|error| error.to_string())?,
            None => CompanyIdentityV1::new(
                self.aggregation_kind,
                self.faction_id.clone(),
                self.normalized_sector.clone(),
                self.independent_market_id.clone(),
                self.generation,
                self.display_name_key.clone(),
            )
            .map_err(|error| error.to_string())?,
        };
        if identity.company_id() != self.company_id
            || identity.aggregation_kind() != self.aggregation_kind
        {
            return Err("company lifecycle wire company identity mismatch".to_owned());
        }
        Ok(identity)
    }
}

impl CompanyMarketObservationWireV1 {
    fn try_into_domain(&self) -> Result<CompanyMarketObservationV1, String> {
        CompanyMarketObservationV1::new(
            self.market_id.clone(),
            self.market_instance_id.clone(),
            self.market_fingerprint_hash.clone(),
            self.owner_faction_id.clone(),
            self.ownership,
            self.visibility,
            self.normalized_sector.clone(),
            self.sector_classified,
            RatePpm::from_unit_interval(self.coverage_ppm).map_err(|error| error.to_string())?,
            self.economic_flow_proxy,
            self.asset_proxy,
            self.readable,
            self.active_economy,
            self.market_generation,
            self.replacement_evidence,
        )
        .map_err(|error| error.to_string())
    }
}

impl CompanyLifecycleEventWireV1 {
    fn try_into_domain(&self) -> Result<CompanyLifecycleEventV1, String> {
        let before_state = self
            .before_state
            .as_ref()
            .map(CompanyLifecycleStateWireV1::try_into_domain)
            .transpose()?;
        let after_state = self.after_state.try_into_domain()?;
        let event = CompanyLifecycleEventV1::new(
            self.event_id.clone(),
            self.idempotency_key.clone(),
            self.company_id.clone(),
            before_state,
            after_state,
            self.game_day,
            self.source_observation_hash.clone(),
            self.reason_code,
            self.policy_hash.clone(),
        )
        .map_err(|error| error.to_string())?;
        if event.event_hash() != self.event_hash {
            return Err("company lifecycle wire eventHash mismatch".to_owned());
        }
        Ok(event)
    }
}

impl CompanyObservationBatchWireV1 {
    fn try_into_domain(&self) -> Result<CompanyObservationBatchV1, String> {
        let observations = self
            .observations
            .iter()
            .map(CompanyMarketObservationWireV1::try_into_domain)
            .collect::<Result<Vec<_>, _>>()?;
        CompanyObservationBatchV1::new_with_preserved_order(
            self.scan_id.clone(),
            self.idempotency_key.clone(),
            self.capture_sequence,
            self.game_day,
            self.scan_status,
            self.adapter_enabled,
            self.baseline_ready,
            self.environment_generation,
            self.source_observation_hash.clone(),
            observations,
            self.deletion_evidence_market_ids.clone(),
            true,
        )
        .map_err(|error| error.to_string())
    }
}

impl CompanyLifecycleBatchRecordWireV1 {
    fn try_into_domain(
        &self,
        events_by_id: &BTreeMap<String, CompanyLifecycleEventV1>,
    ) -> Result<CompanyLifecycleBatchRecordV1, String> {
        let batch = self.batch.try_into_domain()?;
        if batch.batch_hash() != self.batch_hash {
            return Err("company lifecycle wire batchHash mismatch".to_owned());
        }
        let mut events = Vec::with_capacity(self.event_ids.len());
        for event_id in &self.event_ids {
            events.push(events_by_id.get(event_id).cloned().ok_or_else(|| {
                "company lifecycle wire batch references unknown event".to_owned()
            })?);
        }
        let record = CompanyLifecycleBatchRecordV1::new(batch, self.policy_hash.clone(), events)
            .map_err(|error| error.to_string())?;
        if record.record_hash() != self.record_hash {
            return Err("company lifecycle wire recordHash mismatch".to_owned());
        }
        Ok(record)
    }
}

#[cfg(test)]
pub(crate) fn to_json_value(
    snapshot: &CompanyLifecycleSnapshotV1,
) -> Result<Value, serde_json::Error> {
    serde_json::to_value(CompanyLifecycleSnapshotWireV1::from(snapshot))
}

// @sxb-wire-bindings-begin live_runtime_company_lifecycle_wire.rs
#[path = "wire_generated/live_runtime_company_lifecycle_wire.rs"]
mod _sxb_wire_generated_live_runtime_company_lifecycle_wire;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_lifecycle_wire::*;
// @sxb-wire-bindings-end live_runtime_company_lifecycle_wire.rs

#[cfg(test)]
mod tests {
    use super::{to_json_value, CompanyLifecycleSnapshotWireV1};
    use serde_json::json;
    use sxb_corporate::{decode_company_lifecycle_snapshot, CompanyLifecycleSnapshotV1};

    const COMPANY_SNAPSHOT_JSON: &str =
        include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");

    #[test]
    fn exposes_camel_case_snapshot_and_rejects_hash_or_order_tampering(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = CompanyLifecycleSnapshotV1::empty()?;
        let value = to_json_value(&snapshot)?;
        assert_eq!(
            value,
            json!({
                "schemaVersion": 1,
                "canonicalEncodingVersion": 1,
                "environmentGeneration": -1,
                "states": [],
                "events": [],
                "batches": [],
                "stateHash": snapshot.state_hash(),
            })
        );
        let wire: CompanyLifecycleSnapshotWireV1 = serde_json::from_value(value)?;
        assert_eq!(wire.try_into_domain()?, snapshot);

        let mut tampered = wire.clone();
        tampered.state_hash = "f".repeat(64);
        assert!(tampered.try_into_domain().is_err());

        let mut wrong_version = wire;
        wrong_version.schema_version = 2;
        assert!(wrong_version.try_into_domain().is_err());
        Ok(())
    }

    #[test]
    fn maps_non_empty_snapshot_to_closed_camel_case_wire_and_rejects_nested_hash_tamper(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = decode_company_lifecycle_snapshot(
            COMPANY_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']),
        )?;
        let value = to_json_value(&snapshot)?;
        assert_eq!(value["schemaVersion"], 1);
        assert!(value.get("schema_version").is_none());
        assert_eq!(
            value["states"][0]["identity"]["companyId"],
            snapshot.states()[0].identity().company_id()
        );
        assert_eq!(value["states"][0]["coveragePpm"], 750_000);
        assert!(value["states"][0]["identity"]["catalogOrigin"].is_null());
        assert_eq!(
            value["batches"][0]["batch"]["observations"][0]["marketInstanceId"],
            "sxb-market-a"
        );
        let wire: CompanyLifecycleSnapshotWireV1 = serde_json::from_value(value.clone())?;
        assert_eq!(wire.try_into_domain()?, snapshot);

        let mut tampered = value;
        tampered["states"][0]["stateHash"] = json!("f".repeat(64));
        let tampered: CompanyLifecycleSnapshotWireV1 = serde_json::from_value(tampered)?;
        assert!(tampered.try_into_domain().is_err());
        Ok(())
    }
}
