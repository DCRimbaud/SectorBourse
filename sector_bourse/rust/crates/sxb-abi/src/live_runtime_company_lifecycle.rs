//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_company_lifecycle.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   在 live handle 上承载公司生命周期状态机的观察、所有权复核、结算暂存与发布命令，并以
//!   单一 camelCase typed 对象返回完整快照；Java 只做 DTO 映射，不解析规范 JSON 或重算哈希。
//!
//! 边界与不变量：
//!   所有命令都必须通过 generation/sequence 栅栏；公司目录在首次安装或恢复后保持固定，
//!   拒绝静默切换。任何状态变更先在候选副本完成，再通过统一 committed 提交发布。
//!
//! 失败语义：
//!   非法请求、目录不一致、状态机拒绝或快照编码失败都返回稳定错误；未提交的候选和暂存
//!   结算不得改变已提交状态哈希。
//!
//! 最近修改：2026-12-21
//! SXB-RUST-FILE-HEADER:END

#[cfg(test)]
use super::{
    attach_observation, commit_committed_candidate, guarded, parse_request, LiveHandleResponse,
};
use super::{
    commit_committed_candidate_typed, fence, fence_generation, run_handle,
    share_company_day_domain, HandleEntry, LiveCommittedStateV1, LiveFailure, Observation,
};
use crate::live_runtime_company_lifecycle_wire::CompanyLifecycleSnapshotWireV1;
use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::{json, Value};
use sxb_corporate::{
    decode_company_catalog_binary, CompanyCatalogEntryV1, CompanyCatalogV1, CompanyDayDomainV1,
    CompanyDayError, CompanyDaySnapshotV1, CompanyError, CompanyLifecycleEngineV1,
    CompanyLifecycleMutationResultV1, CompanyLifecyclePolicyV1, CompanyLifecycleReasonCodeV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility,
    CompanyObservationBatchV1, CompanyScanStatus, CompanySettlementCandidateV1,
};
use sxb_types::RatePpm;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedCompanyLifecycleCommandRequest {
    expected_generation: String,
    expected_sequence: u64,
    kind: String,
    catalog_snapshot: Option<Vec<u8>>,
    catalog_entries: Option<Vec<CompanyCatalogEntryRequest>>,
    snapshot: Option<CompanyLifecycleSnapshotWireV1>,
    batch: Option<CompanyObservationBatchRequest>,
    policy: Option<CompanyLifecyclePolicyRequest>,
    company_id: Option<String>,
    game_day: Option<u64>,
    source_observation_hash: Option<String>,
    idempotency_key: Option<String>,
    expected_state_hash: Option<String>,
    settlement_id: Option<String>,
    settlement_evidence_hash: Option<String>,
    candidate_id: Option<u64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedCompanyLifecycleReadRequest {
    expected_generation: String,
    expected_sequence: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CompanyCatalogEntryRequest {
    pub(super) company_id: String,
    pub(super) profile_id: String,
    pub(super) source_mod_id: String,
    pub(super) faction_id: String,
    pub(super) category_id: String,
    pub(super) chinese_name: String,
    pub(super) english_name: String,
    pub(super) ticker: String,
    pub(super) catalog_source: String,
    pub(super) runtime_state: String,
    pub(super) display_name_override: Option<String>,
}

impl CompanyCatalogEntryRequest {
    pub(super) fn to_domain(&self) -> Result<CompanyCatalogEntryV1, CompanyError> {
        let entry = CompanyCatalogEntryV1::new(
            self.company_id.clone(),
            self.profile_id.clone(),
            self.source_mod_id.clone(),
            self.faction_id.clone(),
            self.category_id.clone(),
            self.chinese_name.clone(),
            self.english_name.clone(),
            self.ticker.clone(),
            self.catalog_source.clone(),
            self.runtime_state.clone(),
        )?;
        entry.with_display_name_override(self.display_name_override.clone())
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CompanyObservationBatchRequest {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: u64,
    game_day: u64,
    scan_status: CompanyScanStatus,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: u64,
    source_observation_hash: String,
    observations: Vec<CompanyMarketObservationRequest>,
    deletion_evidence_market_ids: Vec<String>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyMarketObservationRequest {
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

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CompanyLifecyclePolicyRequest {
    schema_version: u32,
    canonical_encoding_version: u32,
    policy_version: String,
    company_listing_min_complete_scans: u32,
    company_listing_min_economic_flow_proxy: u64,
    company_listing_min_asset_proxy: u64,
    company_listing_min_sector_coverage_ppm: i64,
    independent_market_split_enabled: bool,
    independent_market_split_min_market_count: u32,
    independent_market_split_min_coverage_ppm: i64,
    independent_market_split_min_economic_flow_proxy: u64,
    independent_market_split_min_asset_proxy: u64,
    tombstone_consecutive_complete_missing_scans: u32,
    ownership_resolution_stable_scans: u32,
    rebirth_consecutive_complete_scans: u32,
    partial_history_min_valid_scans: u32,
    mature_history_min_valid_scans: u32,
    stale_after_game_days: u32,
    suspension_coverage_threshold_ppm: i64,
    delist_review_coverage_threshold_ppm: i64,
    delist_review_consecutive_complete_scans: u32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CompanyLifecycleCommandResult {
    pub(super) status: String,
    pub(super) reason_code: Option<String>,
    pub(super) event_keys: Vec<String>,
    pub(super) snapshot: CompanyLifecycleSnapshotWireV1,
    pub(super) snapshot_state_hash: String,
    pub(super) candidate_id: Option<u64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CompanyLifecycleSnapshotReadResult {
    pub(super) snapshot: Option<CompanyLifecycleSnapshotWireV1>,
    pub(super) state_hash: Option<String>,
}

impl CompanyObservationBatchRequest {
    pub(super) fn to_domain(
        &self,
        before: &Observation,
    ) -> Result<CompanyObservationBatchV1, LiveFailure> {
        let mut observations = Vec::with_capacity(self.observations.len());
        for item in &self.observations {
            let coverage = rate_ppm(item.coverage_ppm, "coveragePpm", before)?;
            observations.push(
                CompanyMarketObservationV1::new(
                    item.market_id.clone(),
                    item.market_instance_id.clone(),
                    item.market_fingerprint_hash.clone(),
                    item.owner_faction_id.clone(),
                    item.ownership,
                    item.visibility,
                    item.normalized_sector.clone(),
                    item.sector_classified,
                    coverage,
                    item.economic_flow_proxy,
                    item.asset_proxy,
                    item.readable,
                    item.active_economy,
                    item.market_generation,
                    item.replacement_evidence,
                )
                .map_err(|error| company_failure(error, before))?,
            );
        }
        CompanyObservationBatchV1::new(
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
        )
        .map_err(|error| company_failure(error, before))
    }
}

impl CompanyLifecyclePolicyRequest {
    pub(super) fn to_domain(
        &self,
        before: &Observation,
    ) -> Result<CompanyLifecyclePolicyV1, LiveFailure> {
        CompanyLifecyclePolicyV1::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.policy_version.clone(),
            self.company_listing_min_complete_scans,
            self.company_listing_min_economic_flow_proxy,
            self.company_listing_min_asset_proxy,
            rate_ppm(
                self.company_listing_min_sector_coverage_ppm,
                "companyListingMinSectorCoveragePpm",
                before,
            )?,
            self.independent_market_split_enabled,
            self.independent_market_split_min_market_count,
            rate_ppm(
                self.independent_market_split_min_coverage_ppm,
                "independentMarketSplitMinCoveragePpm",
                before,
            )?,
            self.independent_market_split_min_economic_flow_proxy,
            self.independent_market_split_min_asset_proxy,
            self.tombstone_consecutive_complete_missing_scans,
            self.ownership_resolution_stable_scans,
            self.rebirth_consecutive_complete_scans,
            self.partial_history_min_valid_scans,
            self.mature_history_min_valid_scans,
            self.stale_after_game_days,
            rate_ppm(
                self.suspension_coverage_threshold_ppm,
                "suspensionCoverageThresholdPpm",
                before,
            )?,
            rate_ppm(
                self.delist_review_coverage_threshold_ppm,
                "delistReviewCoverageThresholdPpm",
                before,
            )?,
            self.delist_review_consecutive_complete_scans,
        )
        .map_err(|error| company_failure(error, before))
    }
}

struct CommandOutcome {
    result: CompanyLifecycleCommandResult,
    candidate: Option<LiveCommittedStateV1>,
    settlement_update: Option<(u64, CompanySettlementCandidateV1)>,
}

/// 执行一条公司生命周期命令。
#[cfg(test)]
pub(crate) fn company_lifecycle_command(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedCompanyLifecycleCommandRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            if request.expected_sequence != entry.sequence {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HANDLE-SEQUENCE",
                    before,
                ));
            }
            let outcome = execute_command(entry, &request, &before)?;
            if let Some(candidate) = outcome.candidate {
                let result = serde_json::to_value(&outcome.result).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-COMPANY-LIFECYCLE", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
                let response = commit_committed_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "COMPANY_LIFECYCLE_RESULT",
                    result,
                    None,
                )?;
                if let Some((candidate_id, settlement)) = outcome.settlement_update {
                    entry.company_settlements.insert(candidate_id, settlement);
                }
                Ok(response)
            } else {
                if let Some((candidate_id, settlement)) = outcome.settlement_update {
                    entry.company_settlements.insert(candidate_id, settlement);
                }
                let result = serde_json::to_value(&outcome.result).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-COMPANY-LIFECYCLE", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
                Ok(LiveHandleResponse::success(
                    "COMPANY_LIFECYCLE_RESULT",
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

fn company_lifecycle_command_live_typed(
    handle_id: u64,
    request: FencedCompanyLifecycleCommandRequest,
) -> Result<(Observation, &'static str, CompanyLifecycleCommandResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        if request.expected_sequence != entry.sequence {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
        let outcome = execute_command(entry, &request, &before)?;
        if let Some(candidate) = outcome.candidate {
            let response = commit_committed_candidate_typed(
                entry,
                candidate,
                before,
                "COMPANY_LIFECYCLE_RESULT",
                outcome.result,
            )?;
            if let Some((candidate_id, settlement)) = outcome.settlement_update {
                entry.company_settlements.insert(candidate_id, settlement);
            }
            Ok(response)
        } else {
            if let Some((candidate_id, settlement)) = outcome.settlement_update {
                entry.company_settlements.insert(candidate_id, settlement);
            }
            Ok((before, "COMPANY_LIFECYCLE_RESULT", outcome.result))
        }
    })
}

/// 读取当前公司生命周期规范快照。
#[cfg(test)]
pub(crate) fn read_company_lifecycle_snapshot(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedCompanyLifecycleReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let result = match entry.committed.company_day.as_deref() {
                Some(shared) => {
                    let (snapshot, state_hash) =
                        encode_engine_snapshot(shared.domain.lifecycle(), &before)?;
                    json!({
                        "snapshot": snapshot,
                        "stateHash": state_hash,
                    })
                }
                None => json!({
                    "snapshot": null,
                    "stateHash": null,
                }),
            };
            Ok((before, result))
        }) {
            Ok((before, result)) => LiveHandleResponse::success(
                "COMPANY_LIFECYCLE_SNAPSHOT",
                handle_id,
                before,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn read_company_lifecycle_snapshot_live_typed(
    handle_id: u64,
    request: FencedCompanyLifecycleReadRequest,
) -> Result<
    (
        Observation,
        &'static str,
        CompanyLifecycleSnapshotReadResult,
    ),
    LiveFailure,
> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let result = match entry.committed.company_day.as_deref() {
            Some(shared) => {
                let (snapshot, state_hash) =
                    encode_engine_snapshot(shared.domain.lifecycle(), &before)?;
                CompanyLifecycleSnapshotReadResult {
                    snapshot: Some(snapshot),
                    state_hash: Some(state_hash),
                }
            }
            None => CompanyLifecycleSnapshotReadResult {
                snapshot: None,
                state_hash: None,
            },
        };
        Ok((before, "COMPANY_LIFECYCLE_SNAPSHOT", result))
    })
}

fn execute_command(
    entry: &mut HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    match request.kind.as_str() {
        "INSTALL_SNAPSHOT" => install_snapshot(entry, request, before),
        "OBSERVE" => observe(entry, request, before),
        "MARK_SETTLED" => mark_settled(entry, request, before),
        "RESOLVE_OWNERSHIP" => resolve_ownership(entry, request, before),
        "PREPARE_SETTLED" => prepare_settled(entry, request, before),
        "PUBLISH_PREPARED" => publish_prepared(entry, request, before),
        "ROLLBACK_PREPARED" => rollback_prepared(entry, request, before),
        unknown => Err(invalid_request(
            format!("unknown company lifecycle command: {unknown}"),
            before,
        )),
    }
}

fn install_snapshot(
    entry: &mut HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let snapshot_wire = request
        .snapshot
        .as_ref()
        .ok_or_else(|| invalid_request("snapshot is required", before))?;
    let snapshot = snapshot_wire
        .try_into_domain()
        .map_err(|message| invalid_request(message, before))?;
    let catalog = request_catalog(request, before)?;
    let day_snapshot = CompanyDaySnapshotV1::from_legacy_lifecycle_snapshot(snapshot.clone())
        .map_err(|error| company_day_failure(error, before))?;
    let domain = CompanyDayDomainV1::restore(day_snapshot, catalog.clone())
        .map_err(|error| company_day_failure(error, before))?;
    let (snapshot_wire, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
    let existing_matches = entry
        .committed
        .company_day
        .as_deref()
        .is_some_and(|shared| {
            shared.lifecycle_state_hash == snapshot.state_hash()
                && shared.domain.lifecycle().catalog() == &catalog
                && shared
                    .snapshot()
                    .is_ok_and(|value| value.lifecycle() == &snapshot)
        });
    if existing_matches {
        return Ok(CommandOutcome {
            result: command_result("UNCHANGED", None, &[], snapshot_wire, &state_hash, None),
            candidate: None,
            settlement_update: None,
        });
    }
    if entry
        .committed
        .company_day
        .as_deref()
        .is_some_and(|shared| !shared.domain.shutdown_baseline().is_empty())
    {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-COMPANY-DAY", before.clone()).diagnostic_with(
                "legacy company lifecycle install cannot replace a committed shutdown baseline",
            ),
        );
    }
    let shared = share_company_day_domain(domain)?;
    let mut committed = entry.committed.clone();
    committed.company_day = Some(shared);
    entry.company_settlements.clear();
    Ok(CommandOutcome {
        result: command_result("APPLIED", None, &[], snapshot_wire, &state_hash, None),
        candidate: Some(committed),
        settlement_update: None,
    })
}

fn observe(
    entry: &HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let batch_request = request
        .batch
        .as_ref()
        .ok_or_else(|| invalid_request("batch is required", before))?;
    let policy_request = request
        .policy
        .as_ref()
        .ok_or_else(|| invalid_request("policy is required", before))?;
    let batch = batch_request.to_domain(before)?;
    let policy = policy_request.to_domain(before)?;
    let (mut domain, _) = candidate_domain(entry, request, before)?;
    let mutation = domain.lifecycle_mut().observe(&batch, &policy);
    if mutation.status().persisted_name() == "APPLIED" {
        let (snapshot, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
        let shared = share_company_day_domain(domain)?;
        let mut committed = entry.committed.clone();
        committed.company_day = Some(shared);
        return Ok(CommandOutcome {
            result: mutation_result_json(&mutation, snapshot, &state_hash, None),
            candidate: Some(committed),
            settlement_update: None,
        });
    }
    let (snapshot, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
    Ok(CommandOutcome {
        result: mutation_result_json(&mutation, snapshot, &state_hash, None),
        candidate: None,
        settlement_update: None,
    })
}

fn mark_settled(
    entry: &HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let company_id = required_string(request.company_id.as_deref(), "companyId", before)?;
    let game_day = required_u64(request.game_day, "gameDay", before)?;
    let source_hash = required_string(
        request.source_observation_hash.as_deref(),
        "sourceObservationHash",
        before,
    )?;
    let idempotency_key =
        required_string(request.idempotency_key.as_deref(), "idempotencyKey", before)?;
    let policy_request = request
        .policy
        .as_ref()
        .ok_or_else(|| invalid_request("policy is required", before))?;
    let policy = policy_request.to_domain(before)?;
    let mut domain = require_domain(entry, before)?.clone();
    let mutation = domain.lifecycle_mut().mark_settled(
        company_id,
        game_day,
        source_hash,
        idempotency_key,
        &policy,
    );
    finish_domain_mutation(entry, domain, &mutation, before)
}

fn resolve_ownership(
    entry: &HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let company_id = required_string(request.company_id.as_deref(), "companyId", before)?;
    let game_day = required_u64(request.game_day, "gameDay", before)?;
    let source_hash = required_string(
        request.source_observation_hash.as_deref(),
        "sourceObservationHash",
        before,
    )?;
    let idempotency_key =
        required_string(request.idempotency_key.as_deref(), "idempotencyKey", before)?;
    let policy_request = request
        .policy
        .as_ref()
        .ok_or_else(|| invalid_request("policy is required", before))?;
    let policy = policy_request.to_domain(before)?;
    let mut domain = require_domain(entry, before)?.clone();
    let mutation = domain.lifecycle_mut().resolve_ownership(
        company_id,
        game_day,
        source_hash,
        idempotency_key,
        &policy,
    );
    finish_domain_mutation(entry, domain, &mutation, before)
}

fn prepare_settled(
    entry: &mut HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let company_id = required_string(request.company_id.as_deref(), "companyId", before)?;
    let expected_state_hash = required_string(
        request.expected_state_hash.as_deref(),
        "expectedStateHash",
        before,
    )?;
    let settlement_id = required_string(request.settlement_id.as_deref(), "settlementId", before)?;
    let evidence_hash = required_string(
        request.settlement_evidence_hash.as_deref(),
        "settlementEvidenceHash",
        before,
    )?;
    let game_day = required_u64(request.game_day, "gameDay", before)?;
    let engine = require_domain(entry, before)?.lifecycle();
    let candidate = engine
        .prepare_settled(
            company_id,
            expected_state_hash,
            settlement_id,
            evidence_hash,
            game_day,
        )
        .map_err(|error| company_failure(error, before))?;
    let candidate_id = entry.next_company_settlement_id;
    let next_id = candidate_id
        .checked_add(1)
        .ok_or_else(|| invalid_request("company settlement candidate id overflow", before))?;
    let (snapshot, state_hash) = encode_engine_snapshot(engine, before)?;
    entry.next_company_settlement_id = next_id;
    Ok(CommandOutcome {
        result: command_result(
            "PREPARED",
            None,
            &[],
            snapshot,
            &state_hash,
            Some(candidate_id),
        ),
        candidate: None,
        settlement_update: Some((candidate_id, candidate)),
    })
}

fn publish_prepared(
    entry: &HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let candidate_id = required_u64(request.candidate_id, "candidateId", before)?;
    let stored = entry
        .company_settlements
        .get(&candidate_id)
        .cloned()
        .ok_or_else(|| invalid_request("company settlement candidate is unknown", before))?;
    let mut domain = require_domain(entry, before)?.clone();
    let mut candidate = stored.clone();
    domain
        .lifecycle_mut()
        .publish_prepared(&mut candidate)
        .map_err(|error| company_failure(error, before))?;
    if candidate.is_published() == stored.is_published() {
        let (snapshot, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
        return Ok(CommandOutcome {
            result: command_result(
                "UNCHANGED",
                None,
                &[],
                snapshot,
                &state_hash,
                Some(candidate_id),
            ),
            candidate: None,
            settlement_update: Some((candidate_id, candidate)),
        });
    }
    let (snapshot, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
    let shared = share_company_day_domain(domain)?;
    let mut committed = entry.committed.clone();
    committed.company_day = Some(shared);
    Ok(CommandOutcome {
        result: command_result(
            "PUBLISHED",
            None,
            &[],
            snapshot,
            &state_hash,
            Some(candidate_id),
        ),
        candidate: Some(committed),
        settlement_update: Some((candidate_id, candidate)),
    })
}

fn rollback_prepared(
    entry: &HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let candidate_id = required_u64(request.candidate_id, "candidateId", before)?;
    let stored = entry
        .company_settlements
        .get(&candidate_id)
        .cloned()
        .ok_or_else(|| invalid_request("company settlement candidate is unknown", before))?;
    let mut domain = require_domain(entry, before)?.clone();
    let mut candidate = stored.clone();
    domain
        .lifecycle_mut()
        .rollback_prepared(&mut candidate)
        .map_err(|error| company_failure(error, before))?;
    if candidate.is_published() == stored.is_published() {
        let (snapshot, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
        return Ok(CommandOutcome {
            result: command_result(
                "UNCHANGED",
                None,
                &[],
                snapshot,
                &state_hash,
                Some(candidate_id),
            ),
            candidate: None,
            settlement_update: Some((candidate_id, candidate)),
        });
    }
    let (snapshot, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
    let shared = share_company_day_domain(domain)?;
    let mut committed = entry.committed.clone();
    committed.company_day = Some(shared);
    Ok(CommandOutcome {
        result: command_result(
            "ROLLED_BACK",
            None,
            &[],
            snapshot,
            &state_hash,
            Some(candidate_id),
        ),
        candidate: Some(committed),
        settlement_update: Some((candidate_id, candidate)),
    })
}

fn finish_domain_mutation(
    entry: &HandleEntry,
    domain: CompanyDayDomainV1,
    mutation: &CompanyLifecycleMutationResultV1,
    before: &Observation,
) -> Result<CommandOutcome, LiveFailure> {
    let changed = mutation.status().persisted_name() == "APPLIED";
    let (snapshot, state_hash) = encode_engine_snapshot(domain.lifecycle(), before)?;
    let candidate = if changed {
        let shared = share_company_day_domain(domain)?;
        let mut committed = entry.committed.clone();
        committed.company_day = Some(shared);
        Some(committed)
    } else {
        None
    };
    Ok(CommandOutcome {
        result: mutation_result_json(mutation, snapshot, &state_hash, None),
        candidate,
        settlement_update: None,
    })
}

fn candidate_domain(
    entry: &HandleEntry,
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<(CompanyDayDomainV1, bool), LiveFailure> {
    let catalog = if request.catalog_entries.is_some() || request.catalog_snapshot.is_some() {
        Some(request_catalog(request, before)?)
    } else {
        None
    };
    match entry.committed.company_day.as_deref() {
        Some(shared) => {
            if let Some(catalog) = catalog {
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
            let catalog = catalog.ok_or_else(|| {
                invalid_request("catalogEntries or catalogSnapshot is required", before)
            })?;
            let domain = CompanyDayDomainV1::new(catalog)
                .map_err(|error| company_day_failure(error, before))?;
            Ok((domain, false))
        }
    }
}

fn request_catalog(
    request: &FencedCompanyLifecycleCommandRequest,
    before: &Observation,
) -> Result<CompanyCatalogV1, LiveFailure> {
    match (
        request.catalog_entries.as_deref(),
        request.catalog_snapshot.as_deref(),
    ) {
        (Some(entries), None) => {
            let mut decoded = Vec::with_capacity(entries.len());
            for entry in entries {
                decoded.push(
                    entry
                        .to_domain()
                        .map_err(|error| company_failure(error, before))?,
                );
            }
            CompanyCatalogV1::of(decoded).map_err(|error| company_failure(error, before))
        }
        (None, Some(snapshot)) => {
            decode_company_catalog_binary(snapshot).map_err(|error| company_failure(error, before))
        }
        (Some(_), Some(_)) => Err(invalid_request(
            "catalogEntries and catalogSnapshot cannot both be provided",
            before,
        )),
        (None, None) => Err(invalid_request(
            "catalogEntries or catalogSnapshot is required",
            before,
        )),
    }
}

fn require_domain<'a>(
    entry: &'a HandleEntry,
    before: &Observation,
) -> Result<&'a CompanyDayDomainV1, LiveFailure> {
    entry
        .committed
        .company_day
        .as_deref()
        .map(|shared| &shared.domain)
        .ok_or_else(|| invalid_request("company day is not initialized", before))
}

fn encode_engine_snapshot(
    engine: &CompanyLifecycleEngineV1,
    before: &Observation,
) -> Result<(CompanyLifecycleSnapshotWireV1, String), LiveFailure> {
    let snapshot = engine
        .capture_snapshot()
        .map_err(|error| company_failure(error, before))?;
    let value = CompanyLifecycleSnapshotWireV1::from(&snapshot);
    Ok((value, snapshot.state_hash().to_owned()))
}

fn mutation_result_json(
    mutation: &CompanyLifecycleMutationResultV1,
    snapshot: CompanyLifecycleSnapshotWireV1,
    state_hash: &str,
    candidate_id: Option<u64>,
) -> CompanyLifecycleCommandResult {
    let event_keys = mutation
        .events()
        .iter()
        .map(|event| event.idempotency_key().to_owned())
        .collect::<Vec<_>>();
    CompanyLifecycleCommandResult {
        status: mutation.status().persisted_name().to_owned(),
        reason_code: mutation
            .reason_code()
            .map(CompanyLifecycleReasonCodeV1::persisted_name)
            .map(str::to_owned),
        event_keys,
        snapshot,
        snapshot_state_hash: state_hash.to_owned(),
        candidate_id,
    }
}

fn command_result(
    status: &str,
    reason_code: Option<&str>,
    event_keys: &[String],
    snapshot: CompanyLifecycleSnapshotWireV1,
    state_hash: &str,
    candidate_id: Option<u64>,
) -> CompanyLifecycleCommandResult {
    CompanyLifecycleCommandResult {
        status: status.to_owned(),
        reason_code: reason_code.map(str::to_owned),
        event_keys: event_keys.to_vec(),
        snapshot,
        snapshot_state_hash: state_hash.to_owned(),
        candidate_id,
    }
}

fn rate_ppm(value: i64, label: &str, before: &Observation) -> Result<RatePpm, LiveFailure> {
    RatePpm::from_unit_interval(value)
        .map_err(|error| invalid_request(format!("{label} is invalid: {error}"), before))
}

fn required_string<'a>(
    value: Option<&'a str>,
    label: &str,
    before: &Observation,
) -> Result<&'a str, LiveFailure> {
    value.ok_or_else(|| invalid_request(format!("{label} is required"), before))
}

fn required_u64(value: Option<u64>, label: &str, before: &Observation) -> Result<u64, LiveFailure> {
    value.ok_or_else(|| invalid_request(format!("{label} is required"), before))
}

pub(super) fn company_failure(error: CompanyError, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMPANY-LIFECYCLE", before.clone())
        .diagnostic_with(error.to_string())
}

fn company_day_failure(error: CompanyDayError, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMPANY-DAY", before.clone())
        .diagnostic_with(error.to_string())
}

fn invalid_request(message: impl Into<String>, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMPANY-LIFECYCLE", before.clone())
        .diagnostic_with(message)
}

// @sxb-wire-bindings-begin live_runtime_company_lifecycle.rs
#[path = "wire_generated/live_runtime_company_lifecycle.rs"]
mod _sxb_wire_generated_live_runtime_company_lifecycle;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_lifecycle::*;
// @sxb-wire-bindings-end live_runtime_company_lifecycle.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::json;
    use sxb_corporate::{
        decode_company_lifecycle_snapshot, encode_company_catalog_binary, CompanyCatalogEntryV1,
        CompanyCatalogOriginV1, CompanyCatalogV1, CompanyIdentityV1, CompanyLifecycleSnapshotV1,
        InstrumentLifecycle,
    };

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn typed_snapshot(
        value: &Value,
    ) -> Result<CompanyLifecycleSnapshotV1, Box<dyn std::error::Error>> {
        let wire: CompanyLifecycleSnapshotWireV1 = serde_json::from_value(value.clone())?;
        wire.try_into_domain()
            .map_err(|message| std::io::Error::new(std::io::ErrorKind::InvalidData, message).into())
    }

    fn catalog() -> Result<CompanyCatalogV1, Box<dyn std::error::Error>> {
        let identity = CompanyIdentityV1::from_catalog(
            CompanyCatalogOriginV1::new(
                "source".to_owned(),
                "hegemony".to_owned(),
                "industry".to_owned(),
                "profile-a".to_owned(),
            )?,
            "heavy_industry".to_owned(),
            0,
            "company.catalog".to_owned(),
        )?;
        Ok(CompanyCatalogV1::of(vec![CompanyCatalogEntryV1::new(
            identity.company_id().to_owned(),
            "profile-a".to_owned(),
            "source".to_owned(),
            "hegemony".to_owned(),
            "industry".to_owned(),
            "天工集团".to_owned(),
            "Tiangong".to_owned(),
            "TG01".to_owned(),
            "builtin".to_owned(),
            "active".to_owned(),
        )?])?)
    }

    fn catalog_snapshot() -> Result<Vec<u8>, Box<dyn std::error::Error>> {
        Ok(encode_company_catalog_binary(&catalog()?)?)
    }

    fn catalog_entries() -> Result<Value, Box<dyn std::error::Error>> {
        let catalog = catalog()?;
        let entry = catalog
            .entries()
            .first()
            .ok_or("catalog entry is missing")?;
        Ok(json!([{
            "companyId": entry.company_id(),
            "profileId": entry.profile_id(),
            "sourceModId": entry.source_mod_id(),
            "factionId": entry.faction_id(),
            "categoryId": entry.category_id(),
            "chineseName": entry.chinese_name(),
            "englishName": entry.english_name(),
            "ticker": entry.ticker(),
            "catalogSource": entry.catalog_source(),
            "runtimeState": entry.runtime_state(),
            "displayNameOverride": entry.display_name_override()
        }]))
    }

    fn policy_json() -> Value {
        json!({
            "schemaVersion": 1,
            "canonicalEncodingVersion": 1,
            "policyVersion": "company-lifecycle-abi-v1",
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

    fn batch_json(day: u64, replacement_evidence: bool) -> Value {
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
                "replacementEvidence": replacement_evidence
            }],
            "deletionEvidenceMarketIds": []
        })
    }

    fn request(
        generation: &str,
        sequence: u64,
        kind: &str,
        extra: Value,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let mut body = json!({
            "expectedGeneration": generation,
            "expectedSequence": sequence,
            "kind": kind
        });
        if let (Some(target), Some(source)) = (body.as_object_mut(), extra.as_object()) {
            for (key, value) in source {
                target.insert(key.clone(), value.clone());
            }
        }
        Ok(serde_json::to_string(&body)?)
    }

    fn dispatch(
        handle_id: u64,
        operation: i32,
        request: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let encoded = dispatch_live_runtime_buffer_operation(handle_id, operation, request)
            .map_err(|status| format!("dispatch failed: {status}"))?;
        response(&encoded)
    }

    #[test]
    fn observe_lists_and_round_trips_through_committed_restore(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let generation = "0000000001";
        let catalog = catalog_snapshot()?;
        let typed_catalog = catalog_entries()?;
        let first = request(
            generation,
            0,
            "OBSERVE",
            json!({
                "catalogEntries": typed_catalog,
                "batch": batch_json(1, false),
                "policy": policy_json()
            }),
        )?;
        let first = dispatch(handle_id, 100, &first)?;
        assert_eq!(first["status"], "COMPANY_LIFECYCLE_RESULT");
        assert_eq!(first["sequence"], 1);
        assert_eq!(first["result"]["status"], "APPLIED");
        let second = request(
            generation,
            1,
            "OBSERVE",
            json!({
                "catalogSnapshot": catalog,
                "batch": batch_json(2, false),
                "policy": policy_json()
            }),
        )?;
        let second = dispatch(handle_id, 100, &second)?;
        assert_eq!(second["result"]["status"], "APPLIED");
        assert_eq!(second["sequence"], 2);
        let read_request = serde_json::to_string(&json!({
            "expectedGeneration": generation,
            "expectedSequence": 2
        }))?;
        let snapshot_response = dispatch(handle_id, 101, &read_request)?;
        let snapshot = typed_snapshot(&snapshot_response["result"]["snapshot"])?;
        assert_eq!(
            snapshot_response["result"]["stateHash"].as_str(),
            Some(snapshot.state_hash())
        );
        let before_handle_snapshot = response(&super::super::snapshot(handle_id))?;
        let metadata_snapshot = decode_company_lifecycle_snapshot(
            before_handle_snapshot["result"]["companyLifecycleJson"]
                .as_str()
                .ok_or("companyLifecycleJson is missing")?,
        )?;
        assert_eq!(
            metadata_snapshot, snapshot,
            "committed metadata and typed read must expose the same snapshot"
        );
        let restore_request =
            super::super::committed_restore_request_from_snapshot(&before_handle_snapshot)
                .map_err(|error| error.to_string())?;
        let restored = response(&super::super::restore(&restore_request))?;
        assert_eq!(restored["status"], "RESTORED");
        let restored_handle = handle(&restored)?;
        let after = response(&super::super::snapshot(restored_handle))?;
        assert_eq!(after["stateHash"], before_handle_snapshot["stateHash"]);
        assert_eq!(
            after["result"]["companyLifecycleJson"],
            before_handle_snapshot["result"]["companyLifecycleJson"]
        );
        Ok(())
    }

    #[test]
    fn settlement_publish_rollback_and_idempotency_preserve_committed_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let generation = "0000000001";
        let catalog = catalog_snapshot()?;
        let first = dispatch(
            handle_id,
            100,
            &request(
                generation,
                0,
                "OBSERVE",
                json!({
                    "catalogSnapshot": catalog,
                    "batch": batch_json(1, false),
                    "policy": policy_json()
                }),
            )?,
        )?;
        let second = dispatch(
            handle_id,
            100,
            &request(
                generation,
                1,
                "OBSERVE",
                json!({
                    "catalogSnapshot": catalog,
                    "batch": batch_json(2, false),
                    "policy": policy_json()
                }),
            )?,
        )?;
        let third = dispatch(
            handle_id,
            100,
            &request(
                generation,
                2,
                "OBSERVE",
                json!({
                    "catalogSnapshot": catalog,
                    "batch": batch_json(3, true),
                    "policy": policy_json()
                }),
            )?,
        )?;
        assert_eq!(first["result"]["status"], "APPLIED");
        assert_eq!(second["result"]["status"], "APPLIED");
        assert_eq!(third["result"]["status"], "APPLIED");
        let snapshot = typed_snapshot(&third["result"]["snapshot"])?;
        assert_eq!(
            third["result"]["snapshotStateHash"].as_str(),
            Some(snapshot.state_hash())
        );
        let state = snapshot
            .states()
            .first()
            .ok_or("company state is missing")?;
        assert_eq!(
            state.instrument_lifecycle(),
            InstrumentLifecycle::DelistPending
        );
        let prepared = dispatch(
            handle_id,
            100,
            &request(
                generation,
                3,
                "PREPARE_SETTLED",
                json!({
                    "companyId": state.identity().company_id(),
                    "expectedStateHash": state.state_hash(),
                    "settlementId": "settlement-abi-1",
                    "settlementEvidenceHash": "c".repeat(64),
                    "gameDay": 4
                }),
            )?,
        )?;
        assert_eq!(prepared["result"]["status"], "PREPARED");
        assert_eq!(prepared["sequence"], 3);
        let candidate_id = prepared["result"]["candidateId"]
            .as_u64()
            .ok_or("candidateId is missing")?;
        let published = dispatch(
            handle_id,
            100,
            &request(
                generation,
                3,
                "PUBLISH_PREPARED",
                json!({"candidateId": candidate_id}),
            )?,
        )?;
        assert_eq!(published["result"]["status"], "PUBLISHED");
        assert_eq!(published["sequence"], 4);
        let settled_snapshot = typed_snapshot(&published["result"]["snapshot"])?;
        assert_eq!(
            settled_snapshot.states()[0].instrument_lifecycle(),
            InstrumentLifecycle::Settled
        );
        let rolled_back = dispatch(
            handle_id,
            100,
            &request(
                generation,
                4,
                "ROLLBACK_PREPARED",
                json!({"candidateId": candidate_id}),
            )?,
        )?;
        assert_eq!(rolled_back["result"]["status"], "ROLLED_BACK");
        assert_eq!(rolled_back["sequence"], 5);
        assert_eq!(
            rolled_back["result"]["snapshot"],
            third["result"]["snapshot"]
        );
        let replayed = dispatch(
            handle_id,
            100,
            &request(
                generation,
                5,
                "OBSERVE",
                json!({
                    "catalogSnapshot": catalog,
                    "batch": batch_json(3, true),
                    "policy": policy_json()
                }),
            )?,
        )?;
        assert_eq!(replayed["result"]["status"], "REPLAYED");
        assert_eq!(replayed["sequence"], 5);
        let conflict = dispatch(
            handle_id,
            100,
            &request(
                generation,
                5,
                "OBSERVE",
                json!({
                    "catalogSnapshot": catalog,
                    "batch": batch_json(4, false),
                    "policy": policy_json()
                }),
            )?,
        )?;
        assert_eq!(conflict["result"]["status"], "APPLIED");
        let mut conflicting_batch = batch_json(5, false);
        conflicting_batch["idempotencyKey"] = json!("batch-4");
        let conflict = dispatch(
            handle_id,
            100,
            &request(
                generation,
                6,
                "OBSERVE",
                json!({
                    "catalogSnapshot": catalog,
                    "batch": conflicting_batch,
                    "policy": policy_json()
                }),
            )?,
        )?;
        assert_eq!(conflict["result"]["status"], "CONFLICT");
        assert_eq!(conflict["sequence"], 6);
        Ok(())
    }
}
