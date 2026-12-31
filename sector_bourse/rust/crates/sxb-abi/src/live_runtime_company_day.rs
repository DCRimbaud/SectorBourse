//! 公司日 ABI 入口。
//!
//! 职责：在 live handle 的同一 committed 候选中执行完整公司生命周期观察与停产基线更新，
//! 并返回组合快照、生命周期快照及停产原始事实账。
//!
//! 边界：所有写入先通过 generation/sequence 栅栏和候选校验；拒绝、冲突或失败不得推进
//! sequence，也不得发布半更新状态。
//!
//! 最近修改：2026-12-28。

use super::company_lifecycle::{
    company_failure, CompanyLifecyclePolicyRequest, CompanyObservationBatchRequest,
};
#[cfg(test)]
use super::{
    attach_observation, commit_committed_candidate, guarded, parse_request, LiveHandleResponse,
};
use super::{
    commit_committed_candidate_typed, fence_generation, run_handle, share_company_day_domain,
    HandleEntry, LiveFailure,
};
use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::Value;
use sxb_corporate::{
    decode_company_catalog_binary, CompanyDayDomainV1, CompanyDayError, CompanyDayMutationResultV1,
    CompanyDayMutationStatusV1, CompanyDayReasonCodeV1, CompanyLifecycleMutationStatusV1,
    CompanyLifecycleReasonCodeV1, CompanyQuarterlyFinancialObservationV1,
    IndustryDisruptionFacilityEvidenceV1, MobileOperatingObservationV1,
    ShutdownBaselineObservationV1,
};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedCompanyDayRequest {
    expected_generation: String,
    expected_sequence: u64,
    #[serde(default)]
    catalog_snapshot: Option<Vec<u8>>,
    batch: Option<CompanyObservationBatchRequest>,
    policy: Option<CompanyLifecyclePolicyRequest>,
    game_day: Option<u64>,
    #[serde(default)]
    shutdown_evidence: Option<Vec<ShutdownFacilityRequest>>,
    #[serde(default)]
    mobile_operating_observations: Vec<MobileOperatingObservationRequest>,
    #[serde(default)]
    quarterly_financial_observations: Vec<QuarterlyFinancialObservationRequest>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct MobileOperatingObservationRequest {
    pub(crate) company_id: String,
    pub(crate) source_market_id: String,
    pub(crate) normalized_sector: String,
    pub(crate) source_fingerprint_hash: String,
    pub(crate) economic_flow_proxy: u64,
    pub(crate) asset_proxy: u64,
}

impl MobileOperatingObservationRequest {
    pub(crate) fn from_domain(value: &MobileOperatingObservationV1) -> Self {
        Self {
            company_id: value.company_id().to_owned(),
            source_market_id: value.source_market_id().to_owned(),
            normalized_sector: value.normalized_sector().to_owned(),
            source_fingerprint_hash: value.source_fingerprint_hash().to_owned(),
            economic_flow_proxy: value.economic_flow_proxy(),
            asset_proxy: value.asset_proxy(),
        }
    }

    pub(crate) fn to_domain(
        &self,
        before: &super::Observation,
    ) -> Result<MobileOperatingObservationV1, LiveFailure> {
        MobileOperatingObservationV1::new(
            self.company_id.clone(),
            self.source_market_id.clone(),
            self.normalized_sector.clone(),
            self.source_fingerprint_hash.clone(),
            self.economic_flow_proxy,
            self.asset_proxy,
        )
        .map_err(|error| company_day_failure(error.into(), before))
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct QuarterlyFinancialObservationRequest {
    pub(crate) company_id: String,
    pub(crate) instrument_id: String,
    pub(crate) income_known_sum_minor_units: i64,
    pub(crate) income_source_count: u32,
    pub(crate) income_present_source_count: u32,
    pub(crate) upkeep_known_sum_minor_units: i64,
    pub(crate) upkeep_source_count: u32,
    pub(crate) upkeep_present_source_count: u32,
}

impl QuarterlyFinancialObservationRequest {
    pub(crate) fn from_domain(value: &CompanyQuarterlyFinancialObservationV1) -> Self {
        Self {
            company_id: value.company_id().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            income_known_sum_minor_units: value.income_known_sum_minor_units(),
            income_source_count: value.income_source_count(),
            income_present_source_count: value.income_present_source_count(),
            upkeep_known_sum_minor_units: value.upkeep_known_sum_minor_units(),
            upkeep_source_count: value.upkeep_source_count(),
            upkeep_present_source_count: value.upkeep_present_source_count(),
        }
    }

    pub(crate) fn to_domain(
        &self,
        before: &super::Observation,
    ) -> Result<CompanyQuarterlyFinancialObservationV1, LiveFailure> {
        CompanyQuarterlyFinancialObservationV1::new(
            self.company_id.clone(),
            self.instrument_id.clone(),
            self.income_known_sum_minor_units,
            self.income_source_count,
            self.income_present_source_count,
            self.upkeep_known_sum_minor_units,
            self.upkeep_source_count,
            self.upkeep_present_source_count,
            None,
        )
        .map_err(|error| company_day_failure(error.into(), before))
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ShutdownFacilityRequest {
    facility_id: String,
    #[serde(default)]
    monthly_income_minor_units: Option<i64>,
    #[serde(default)]
    remaining_disrupted_days_milli: Option<i64>,
    #[serde(default)]
    permanent_damage_minor_units: Option<i64>,
    #[serde(default)]
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CompanyDayResult {
    pub(super) status: String,
    pub(super) reason_code: Option<String>,
    pub(super) lifecycle_status: Option<String>,
    pub(super) lifecycle_reason_code: Option<String>,
    pub(super) shutdown_baseline: String,
    pub(super) event_keys: Vec<String>,
    pub(super) snapshot: Vec<u8>,
    pub(super) snapshot_state_hash: String,
    pub(super) lifecycle_snapshot: Vec<u8>,
    pub(super) lifecycle_state_hash: String,
    pub(super) shutdown_baseline_snapshot: Vec<u8>,
    pub(super) shutdown_baseline_state_hash: String,
    pub(super) shutdown_last_game_day: i64,
    pub(super) shutdown_facility_count: u64,
}

impl ShutdownFacilityRequest {
    pub(super) fn to_domain(
        &self,
        before: &super::Observation,
    ) -> Result<IndustryDisruptionFacilityEvidenceV1, LiveFailure> {
        IndustryDisruptionFacilityEvidenceV1::new(
            self.facility_id.clone(),
            self.monthly_income_minor_units,
            self.remaining_disrupted_days_milli,
            self.permanent_damage_minor_units,
            self.restart_cost_minor_units,
            self.functional,
            self.disrupted,
        )
        .map_err(|error| company_day_failure(error, before))
    }
}

/// 执行一次原子公司日观察。
#[cfg(test)]
pub(crate) fn observe_company_day(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedCompanyDayRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            if request.expected_sequence != entry.sequence {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HANDLE-SEQUENCE",
                    before,
                ));
            }
            let batch = request
                .batch
                .as_ref()
                .ok_or_else(|| invalid_request("batch is required", &before))?
                .to_domain(&before)?;
            let policy = request
                .policy
                .as_ref()
                .ok_or_else(|| invalid_request("policy is required", &before))?
                .to_domain(&before)?;
            let game_day = request
                .game_day
                .ok_or_else(|| invalid_request("gameDay is required", &before))?;
            let (mut domain, _) =
                candidate_domain(entry, request.catalog_snapshot.as_deref(), &before)?;
            let shutdown_baseline = match request.shutdown_evidence.as_ref() {
                Some(items) => ShutdownBaselineObservationV1::Complete(
                    items
                        .iter()
                        .map(|item| item.to_domain(&before))
                        .collect::<Result<Vec<_>, _>>()?,
                ),
                None => ShutdownBaselineObservationV1::NotObserved,
            };
            let mobile_operating_observations = request
                .mobile_operating_observations
                .iter()
                .map(|item| item.to_domain(&before))
                .collect::<Result<Vec<_>, _>>()?;
            let quarterly_financial_observations = request
                .quarterly_financial_observations
                .iter()
                .map(|item| item.to_domain(&before))
                .collect::<Result<Vec<_>, _>>()?;
            let mutation = domain
                .observe_day_with_mobile_and_quarterly_financials(
                    &batch,
                    &policy,
                    game_day,
                    shutdown_baseline,
                    mobile_operating_observations,
                    quarterly_financial_observations,
                )
                .map_err(|error| company_day_failure(error, &before))?;
            let shared = share_company_day_domain(domain)?;
            let result = mutation_result_json(&shared, &mutation, &before)?;
            if mutation.status() == CompanyDayMutationStatusV1::Applied {
                let mut committed = entry.committed.clone();
                committed.company_day = Some(shared);
                commit_committed_candidate(
                    handle_id,
                    entry,
                    committed,
                    before,
                    "COMPANY_DAY_RESULT",
                    result,
                    None,
                )
            } else {
                Ok(LiveHandleResponse::success(
                    "COMPANY_DAY_RESULT",
                    handle_id,
                    before,
                    Some(result),
                    None,
                ))
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn observe_company_day_live_typed(
    handle_id: u64,
    request: FencedCompanyDayRequest,
) -> Result<(super::Observation, &'static str, CompanyDayResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        if request.expected_sequence != entry.sequence {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
        let batch = request
            .batch
            .as_ref()
            .ok_or_else(|| invalid_request("batch is required", &before))?
            .to_domain(&before)?;
        let policy = request
            .policy
            .as_ref()
            .ok_or_else(|| invalid_request("policy is required", &before))?
            .to_domain(&before)?;
        let game_day = request
            .game_day
            .ok_or_else(|| invalid_request("gameDay is required", &before))?;
        let (mut domain, _) =
            candidate_domain(entry, request.catalog_snapshot.as_deref(), &before)?;
        let shutdown_baseline = match request.shutdown_evidence.as_ref() {
            Some(items) => ShutdownBaselineObservationV1::Complete(
                items
                    .iter()
                    .map(|item| item.to_domain(&before))
                    .collect::<Result<Vec<_>, _>>()?,
            ),
            None => ShutdownBaselineObservationV1::NotObserved,
        };
        let mobile_operating_observations = request
            .mobile_operating_observations
            .iter()
            .map(|item| item.to_domain(&before))
            .collect::<Result<Vec<_>, _>>()?;
        let quarterly_financial_observations = request
            .quarterly_financial_observations
            .iter()
            .map(|item| item.to_domain(&before))
            .collect::<Result<Vec<_>, _>>()?;
        let mutation = domain
            .observe_day_with_mobile_and_quarterly_financials(
                &batch,
                &policy,
                game_day,
                shutdown_baseline,
                mobile_operating_observations,
                quarterly_financial_observations,
            )
            .map_err(|error| company_day_failure(error, &before))?;
        let shared = share_company_day_domain(domain)?;
        let result = mutation_result_model(&shared, &mutation, &before)?;
        if mutation.status() == CompanyDayMutationStatusV1::Applied {
            let mut committed = entry.committed.clone();
            committed.company_day = Some(shared);
            commit_committed_candidate_typed(entry, committed, before, "COMPANY_DAY_RESULT", result)
        } else {
            Ok((before, "COMPANY_DAY_RESULT", result))
        }
    })
}

fn candidate_domain(
    entry: &HandleEntry,
    catalog_snapshot: Option<&[u8]>,
    before: &super::Observation,
) -> Result<(CompanyDayDomainV1, bool), LiveFailure> {
    match entry.committed.company_day.as_deref() {
        Some(shared) => {
            if let Some(source) = catalog_snapshot {
                let catalog = decode_company_catalog_binary(source)
                    .map_err(|error| company_failure(error, before))?;
                if shared.domain.lifecycle().catalog() != &catalog {
                    return Err(invalid_request(
                        "company catalog differs from the committed catalog",
                        before,
                    ));
                }
            }
            Ok((shared.domain.clone(), true))
        }
        None => {
            let source = catalog_snapshot
                .ok_or_else(|| invalid_request("catalogSnapshot is required", before))?;
            let catalog = decode_company_catalog_binary(source)
                .map_err(|error| company_failure(error, before))?;
            let domain = CompanyDayDomainV1::new(catalog)
                .map_err(|error| company_day_failure(error, before))?;
            Ok((domain, false))
        }
    }
}

#[cfg(test)]
fn mutation_result_json(
    domain: &super::SharedCompanyDayDomain,
    mutation: &CompanyDayMutationResultV1,
    before: &super::Observation,
) -> Result<Value, LiveFailure> {
    serde_json::to_value(mutation_result_model(domain, mutation, before)?).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-SERIALIZE", before.clone())
            .diagnostic_with(error.to_string())
    })
}

fn mutation_result_model(
    shared: &super::SharedCompanyDayDomain,
    mutation: &CompanyDayMutationResultV1,
    before: &super::Observation,
) -> Result<CompanyDayResult, LiveFailure> {
    // 结果字段直接读取共享域已缓存的编码与增量哈希，不再为 ABI116 物化完整快照。
    let domain = &shared.domain;
    let encoded_error = |error: &str| {
        LiveFailure::with_observation("SXB-LIVE-COMPANY-DAY", before.clone())
            .diagnostic_with(error.to_owned())
    };
    let snapshot_json = shared.encoded_day_bytes().map_err(encoded_error)?.to_vec();
    let lifecycle_snapshot_json = shared
        .encoded_lifecycle_bytes()
        .map_err(encoded_error)?
        .to_vec();
    let shutdown_baseline_json = shared
        .encoded_industry_disruption_bytes()
        .map_err(encoded_error)?
        .to_vec();
    let snapshot_state_hash = domain
        .committed_snapshot_state_hash()
        .map_err(|error| company_day_failure(error, before))?;
    let lifecycle_state_hash = domain
        .committed_lifecycle_state_hash()
        .map_err(|error| company_day_failure(error, before))?;
    let event_keys = mutation
        .events()
        .iter()
        .map(|event| event.idempotency_key().to_owned())
        .collect::<Vec<_>>();
    Ok(CompanyDayResult {
        status: mutation.status().persisted_name().to_owned(),
        reason_code: mutation
            .reason_code()
            .map(CompanyDayReasonCodeV1::persisted_name)
            .map(str::to_owned),
        lifecycle_status: mutation
            .lifecycle_status()
            .map(CompanyLifecycleMutationStatusV1::persisted_name)
            .map(str::to_owned),
        lifecycle_reason_code: mutation
            .lifecycle_reason_code()
            .map(CompanyLifecycleReasonCodeV1::persisted_name)
            .map(str::to_owned),
        shutdown_baseline: mutation.shutdown_baseline().persisted_name().to_owned(),
        event_keys,
        snapshot: snapshot_json,
        snapshot_state_hash,
        lifecycle_snapshot: lifecycle_snapshot_json,
        lifecycle_state_hash,
        shutdown_baseline_snapshot: shutdown_baseline_json,
        shutdown_baseline_state_hash: domain.shutdown_baseline().state_hash().to_owned(),
        shutdown_last_game_day: domain.shutdown_baseline().last_game_day(),
        shutdown_facility_count: u64::try_from(domain.shutdown_baseline().facilities().len())
            .map_err(|_| {
                LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before.clone())
                    .diagnostic_with("shutdown facility count exceeds u64")
            })?,
    })
}

fn company_day_failure(error: CompanyDayError, before: &super::Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMPANY-DAY", before.clone())
        .diagnostic_with(error.to_string())
}

fn invalid_request(message: impl Into<String>, before: &super::Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMPANY-DAY", before.clone()).diagnostic_with(message)
}

// @sxb-wire-bindings-begin live_runtime_company_day.rs
#[path = "wire_generated/live_runtime_company_day.rs"]
mod _sxb_wire_generated_live_runtime_company_day;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_day::*;
// @sxb-wire-bindings-end live_runtime_company_day.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;
    use crate::live_runtime_company_lifecycle_wire::CompanyLifecycleSnapshotWireV1;
    use serde_json::json;
    use sxb_corporate::{
        decode_company_day_snapshot_binary, encode_company_catalog_binary, CompanyCatalogV1,
        CompanyLifecycleSnapshotV1,
    };

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle_id(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn dispatch(
        handle_id: u64,
        operation: i32,
        request: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let encoded = dispatch_live_runtime_buffer_operation(handle_id, operation, request)
            .map_err(|status| format!("dispatch failed with status {status}"))?;
        response(&encoded)
    }

    fn policy_json() -> Value {
        json!({
            "schemaVersion": 1,
            "canonicalEncodingVersion": 1,
            "policyVersion": "company-day-abi-v1",
            "companyListingMinCompleteScans": 2,
            "companyListingMinEconomicFlowProxy": 100,
            "companyListingMinAssetProxy": 200,
            "companyListingMinSectorCoveragePpm": 500000,
            "independentMarketSplitEnabled": true,
            "independentMarketSplitMinMarketCount": 1,
            "independentMarketSplitMinCoveragePpm": 600000,
            "independentMarketSplitMinEconomicFlowProxy": 200,
            "independentMarketSplitMinAssetProxy": 300,
            "tombstoneConsecutiveCompleteMissingScans": 2,
            "ownershipResolutionStableScans": 2,
            "rebirthConsecutiveCompleteScans": 2,
            "partialHistoryMinValidScans": 1,
            "matureHistoryMinValidScans": 2,
            "staleAfterGameDays": 3,
            "suspensionCoverageThresholdPpm": 400000,
            "delistReviewCoverageThresholdPpm": 250000,
            "delistReviewConsecutiveCompleteScans": 2
        })
    }

    fn batch_json(day: u64) -> Value {
        json!({
            "scanId": format!("scan-{day}"),
            "idempotencyKey": format!("batch-{day}"),
            "captureSequence": day,
            "gameDay": day,
            "scanStatus": "COMPLETE",
            "adapterEnabled": true,
            "baselineReady": true,
            "environmentGeneration": 1,
            "sourceObservationHash": "b".repeat(64),
            "observations": [{
                "marketId": "market-a",
                "marketInstanceId": "instance-a",
                "marketFingerprintHash": "a".repeat(64),
                "ownerFactionId": "hegemony",
                "ownership": "NPC",
                "visibility": "VISIBLE",
                "normalizedSector": "heavy_industry",
                "sectorClassified": true,
                "coveragePpm": 800000,
                "economicFlowProxy": 1000,
                "assetProxy": 2000,
                "readable": true,
                "activeEconomy": true,
                "marketGeneration": 1,
                "replacementEvidence": false
            }],
            "deletionEvidenceMarketIds": []
        })
    }

    fn request(sequence: u64, day: u64, catalog: &[u8], facility_id: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "catalogSnapshot": catalog,
            "batch": batch_json(day),
            "policy": policy_json(),
            "gameDay": day,
            "shutdownEvidence": [{
                "facilityId": facility_id,
                "monthlyIncomeMinorUnits": 30000,
                "remainingDisruptedDaysMilli": 60000,
                "permanentDamageMinorUnits": null,
                "restartCostMinorUnits": null,
                "functional": false,
                "disrupted": true
            }]
        })
        .to_string()
    }

    #[test]
    fn observe_company_day_commits_both_domains_and_replays_idempotently(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let initialized_handle = handle_id(&initialized)?;
        let catalog = encode_company_catalog_binary(&CompanyCatalogV1::empty())?;
        let operation = crate::LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY;

        let first = dispatch(
            initialized_handle,
            operation,
            &request(0, 1, &catalog, "market-a:industry-a"),
        )?;
        assert_eq!(first["status"], "COMPANY_DAY_RESULT", "{first}");
        assert_eq!(first["result"]["status"], "APPLIED");
        assert_eq!(first["result"]["shutdownBaseline"], "APPLIED");
        assert_eq!(first["sequence"], 1);
        let snapshot_bytes = first["result"]["snapshot"]
            .as_array()
            .ok_or("company day snapshot is missing")?
            .iter()
            .map(|value| {
                value
                    .as_u64()
                    .and_then(|byte| u8::try_from(byte).ok())
                    .ok_or_else(|| "company day snapshot byte is invalid".to_owned())
            })
            .collect::<Result<Vec<_>, _>>()?;
        let snapshot = decode_company_day_snapshot_binary(&snapshot_bytes)?;
        assert_eq!(snapshot.shutdown_baseline().last_game_day(), 1);
        assert_eq!(snapshot.shutdown_baseline().facilities().len(), 1);

        let view = dispatch(
            initialized_handle,
            crate::LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &json!({
                "schemaVersion": 1,
                "accountId": "acct-alpha",
                "expectedGeneration": "0000000001",
                "expectedSequence": 1
            })
            .to_string(),
        )?;
        assert_eq!(view["status"], "COMMITTED_HOST_VIEW", "{view}");
        assert_eq!(
            view["result"]["sideDomains"]["companyDay"]["status"],
            "AVAILABLE"
        );
        assert_eq!(
            view["result"]["sideDomains"]["industryDisruption"]["status"],
            "AVAILABLE"
        );

        let empty_lifecycle = CompanyLifecycleSnapshotV1::empty()?;
        let install_request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 1,
            "kind": "INSTALL_SNAPSHOT",
            "snapshot": CompanyLifecycleSnapshotWireV1::from(&empty_lifecycle),
            "catalogSnapshot": catalog
        })
        .to_string();
        let rejected = dispatch(
            initialized_handle,
            crate::LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND,
            &install_request,
        )?;
        assert_eq!(rejected["status"], "ERROR", "{rejected}");
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-COMPANY-DAY");
        assert_eq!(rejected["sequence"], 1);

        let replay = dispatch(
            initialized_handle,
            operation,
            &request(1, 1, &catalog, "market-a:industry-a"),
        )?;
        assert_eq!(replay["result"]["status"], "REPLAYED", "{replay}");
        assert_eq!(replay["result"]["shutdownBaseline"], "REPLAYED");
        assert_eq!(replay["sequence"], 1);

        let conflict = dispatch(
            initialized_handle,
            operation,
            &request(1, 1, &catalog, "market-a:industry-b"),
        )?;
        assert_eq!(conflict["status"], "COMPANY_DAY_RESULT", "{conflict}");
        assert_eq!(conflict["result"]["status"], "REJECTED");
        assert_eq!(conflict["result"]["reasonCode"], "SHUTDOWN_DAY_CONFLICT");
        assert_eq!(conflict["sequence"], 1);
        Ok(())
    }

    #[test]
    fn company_day_snapshot_restores_and_keeps_one_committed_observation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let initialized_handle = handle_id(&initialized)?;
        let catalog = encode_company_catalog_binary(&CompanyCatalogV1::empty())?;
        let operation = crate::LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY;
        let applied = dispatch(
            initialized_handle,
            operation,
            &request(0, 2, &catalog, "market-a:industry-a"),
        )?;
        assert_eq!(applied["result"]["status"], "APPLIED", "{applied}");

        let snapshot = response(&super::super::snapshot(initialized_handle))?;
        let metadata = &snapshot["result"];
        assert!(metadata["companyDayJson"].is_string());
        assert!(metadata["companyLifecycleJson"].is_string());
        let restore = super::super::committed_restore_request_from_snapshot(&snapshot)
            .map_err(|error| error.to_string())?;
        let restored = response(&super::super::restore(&restore))?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["stateHash"], snapshot["stateHash"]);
        let restored_handle = handle_id(&restored)?;
        let restored_snapshot = response(&super::super::snapshot(restored_handle))?;
        assert_eq!(
            restored_snapshot["result"]["companyDayJson"],
            metadata["companyDayJson"]
        );
        Ok(())
    }
}
