//! 公司目录严格追加事务 ABI162。
//!
//! 职责：在 live handle 的同一 committed 候选上读取当前目录，或按 generation/sequence 栅栏
//! 原子追加缺失的公司目录条目；已有条目的身份、显示名、Ticker 与生命周期历史保持不变。
//! 边界：只接收并校验完全新增的目录条目；不生成名字、不解析存档、不绕过公司日快照校验。
//! 失败语义：重复键、重复名称/Ticker、非法可移植编号或栅栏不匹配均拒绝且不推进 sequence。

use super::company_economy_equity_closure::{
    company_catalog_entry_value, ContractCompanyCatalogEntry,
};
use super::company_lifecycle::company_failure;
use super::{
    commit_committed_candidate_typed, fence_generation, run_handle, share_company_day_domain,
    HandleEntry, LiveFailure, Observation,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use sxb_corporate::{
    encode_company_catalog_binary, CompanyCatalogEntryV1, CompanyCatalogV1, CompanyDayError,
};

/// ABI162 请求体。
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct FencedCompanyCatalogSyncRequest {
    expected_generation: String,
    expected_sequence: u64,
    #[serde(default)]
    additions: Vec<ContractCompanyCatalogEntry>,
}

/// ABI162 结果体。
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CompanyCatalogSyncResult {
    catalog_entries: Vec<ContractCompanyCatalogEntry>,
    added_count: u32,
    catalog_state_hash: String,
}

fn invalid_request(message: impl Into<String>, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMPANY-CATALOG-SYNC", before.clone())
        .diagnostic_with(message)
}

fn company_day_failure(error: CompanyDayError, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMPANY-CATALOG-SYNC", before.clone())
        .diagnostic_with(error.to_string())
}

fn catalog_state_hash(catalog: &CompanyCatalogV1) -> Result<String, CompanyDayError> {
    let snapshot = encode_company_catalog_binary(catalog)?;
    let digest = Sha256::digest(&snapshot);
    let mut output = String::with_capacity(64);
    for byte in digest {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    Ok(output)
}

fn result_for(
    catalog: &CompanyCatalogV1,
    added_count: u32,
    before: &Observation,
) -> Result<CompanyCatalogSyncResult, LiveFailure> {
    let hash = catalog_state_hash(catalog).map_err(|error| company_day_failure(error, before))?;
    Ok(CompanyCatalogSyncResult {
        catalog_entries: catalog
            .entries()
            .iter()
            .map(company_catalog_entry_value)
            .collect(),
        added_count,
        catalog_state_hash: hash,
    })
}

fn execute_catalog_sync(
    entry: &mut HandleEntry,
    request: FencedCompanyCatalogSyncRequest,
) -> Result<(Observation, &'static str, CompanyCatalogSyncResult), LiveFailure> {
    // ABI162 是旧档目录的严格追加事务，不是全量替换。流程固定为：
    // 1. 先用 generation/sequence 栅栏确认请求针对当前 committed handle；旧栅栏立即拒绝，
    //    防止读档同步与其它写命令交错后把新目录写到过期状态。
    // 2. 在只读共享域上重建并校验每个 additions 条目，空 additions 仅返回当前目录且
    //    sequence 不变，保证幂等读取不会伪造状态推进。
    // 3. append_catalog_entries 在候选副本上校验全局唯一性、可移植编号、双语名称/Ticker
    //    与既有生命周期身份闭包；任何冲突都在提交前失败，不发布部分目录。
    // 4. 只有候选完整通过后才共享 domain、复制 committed 并调用统一候选提交器推进 sequence。
    // 失败恢复：本函数不原地修改 entry；调用方捕获错误后继续保留旧 committed 目录。追加成功
    // 也不改写既有公司身份/历史，只让下一次日观察按新目录重新投影并逐步建立新公司状态。
    let before = entry.observation()?;
    fence_generation(entry, &request.expected_generation, &before)?;
    if request.expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    let shared = entry
        .committed
        .company_day
        .as_deref()
        .ok_or_else(|| invalid_request("company day is not initialized", &before))?;
    let mut additions = Vec::with_capacity(request.additions.len());
    for addition in &request.additions {
        let entry = CompanyCatalogEntryV1::new(
            addition.company_id.clone(),
            addition.profile_id.clone(),
            addition.source_mod_id.clone(),
            addition.faction_id.clone(),
            addition.category_id.clone(),
            addition.chinese_name.clone(),
            addition.english_name.clone(),
            addition.ticker.clone(),
            addition.catalog_source.clone(),
            addition.runtime_state.clone(),
        )
        .and_then(|value| value.with_display_name_override(addition.display_name_override.clone()))
        .map_err(|error| company_failure(error, &before))?;
        additions.push(entry);
    }
    if additions.is_empty() {
        let result = result_for(shared.domain.lifecycle().catalog(), 0, &before)?;
        return Ok((before, "UNCHANGED", result));
    }
    let added_count = u32::try_from(additions.len())
        .map_err(|_| invalid_request("catalog addition count exceeds u32", &before))?;
    let candidate = shared
        .domain
        .append_catalog_entries(additions)
        .map_err(|error| company_day_failure(error, &before))?;
    let result = result_for(candidate.lifecycle().catalog(), added_count, &before)?;
    let shared_candidate = share_company_day_domain(candidate)?;
    let mut committed = entry.committed.clone();
    committed.company_day = Some(shared_candidate);
    commit_committed_candidate_typed(entry, committed, before, "APPLIED", result)
}

fn sync_company_catalog_live_typed(
    handle_id: u64,
    request: FencedCompanyCatalogSyncRequest,
) -> Result<(Observation, &'static str, CompanyCatalogSyncResult), LiveFailure> {
    run_handle(handle_id, |entry| execute_catalog_sync(entry, request))
}

// @sxb-wire-bindings-begin live_runtime_company_catalog_sync.rs
#[path = "wire_generated/live_runtime_company_catalog_sync.rs"]
mod _sxb_wire_generated_live_runtime_company_catalog_sync;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_catalog_sync::*;
// @sxb-wire-bindings-end live_runtime_company_catalog_sync.rs

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};
    use sxb_corporate::derive_company_portable_id_v1;

    #[test]
    fn catalog_sync_result_serializes_camel_case() {
        let empty = CompanyCatalogV1::empty();
        let result = CompanyCatalogSyncResult {
            catalog_entries: Vec::new(),
            added_count: 0,
            catalog_state_hash: catalog_state_hash(&empty).expect("hash"),
        };
        let json = serde_json::to_value(&result).expect("json");
        assert_eq!(json["addedCount"], 0);
        assert_eq!(json["catalogStateHash"].as_str().map(str::len), Some(64));
        assert_eq!(json["catalogEntries"].as_array().map(Vec::len), Some(0));
    }

    fn observe_empty_company_day(handle_id: u64) -> Value {
        let catalog = encode_company_catalog_binary(&CompanyCatalogV1::empty()).expect("catalog");
        let request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "catalogSnapshot": catalog,
            "batch": {
                "scanId": "scan-1",
                "idempotencyKey": "batch-1",
                "captureSequence": 1,
                "gameDay": 1,
                "scanStatus": "COMPLETE",
                "adapterEnabled": true,
                "baselineReady": true,
                "environmentGeneration": 1,
                "sourceObservationHash": "b".repeat(64),
                "observations": [],
                "deletionEvidenceMarketIds": []
            },
            "policy": {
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
            },
            "gameDay": 1
        });
        let response = crate::dispatch_live_runtime_buffer_operation(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY,
            &request.to_string(),
        )
        .expect("company day dispatch");
        serde_json::from_str(&response).expect("company day response")
    }

    fn entry_wire() -> sxb_protocol::generated::sxb::protocol::SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T{
        let profile_id = "company.faction_a.civil.primary".to_owned();
        let company_id = derive_company_portable_id_v1(
            "mod-a".to_owned(),
            "faction-a".to_owned(),
            "civil".to_owned(),
            profile_id.clone(),
        )
        .expect("company id");
        let mut entry =
            sxb_protocol::generated::sxb::protocol::SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T::default();
        entry.company_id = Some(company_id);
        entry.profile_id = Some(profile_id);
        entry.source_mod_id = Some("mod-a".to_owned());
        entry.faction_id = Some("faction-a".to_owned());
        entry.category_id = Some("civil".to_owned());
        entry.chinese_name = Some("晨光公司".to_owned());
        entry.english_name = Some("Dawnlit Company".to_owned());
        entry.ticker = Some("DWN".to_owned());
        entry.catalog_source = Some("RUNTIME_GENERATED".to_owned());
        entry.runtime_state = Some("ELIGIBLE_UNLISTED".to_owned());
        entry
    }

    fn sync_request(
        expected_sequence: u64,
        additions: Vec<sxb_protocol::generated::sxb::protocol::SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T>,
    ) -> sxb_protocol::generated::sxb::protocol::SxbOp162SyncCompanyCatalogRequestV1T {
        let mut request =
            sxb_protocol::generated::sxb::protocol::SxbOp162SyncCompanyCatalogRequestV1T::default();
        request.expected_generation = Some("0000000001".to_owned());
        request.expected_sequence = expected_sequence;
        request.additions = Some(additions);
        request
    }

    #[test]
    fn catalog_read_append_duplicate_rejection_and_sequence_are_atomic() {
        let initialized: Value =
            serde_json::from_str(&super::super::initialize_test_fixture()).expect("fixture");
        let handle_id = initialized["handleId"].as_u64().expect("handle");
        let day = observe_empty_company_day(handle_id);
        assert_eq!(day["status"], "COMPANY_DAY_RESULT", "{day}");
        assert_eq!(day["result"]["status"], "APPLIED", "{day}");

        let empty_read = sync_request(1, Vec::new());
        let read = match super::invoke_op_162_live(handle_id, &empty_read) {
            Ok(value) => value,
            Err(failure) => panic!("empty read failed: {}", failure.code),
        };
        assert_eq!(
            read.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::UNCHANGED
        );
        assert_eq!(
            read.observation.as_ref().map(|value| value.sequence),
            Some(1)
        );

        let append = sync_request(1, vec![entry_wire()]);
        let appended = match super::invoke_op_162_live(handle_id, &append) {
            Ok(value) => value,
            Err(failure) => panic!("append failed: {}", failure.code),
        };
        assert_eq!(
            appended.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::APPLIED
        );
        assert_eq!(
            appended.observation.as_ref().map(|value| value.sequence),
            Some(2)
        );
        match appended.high_result {
            sxb_protocol::OperationResultHighT::SxbOp162SyncCompanyCatalogResultV1(result) => {
                assert_eq!(result.added_count, 1);
                assert_eq!(result.catalog_entries.as_ref().map(Vec::len), Some(1));
                assert_eq!(result.catalog_state_hash.as_deref().map(str::len), Some(64));
            }
            _ => panic!("unexpected op162 result variant"),
        }

        let duplicate = sync_request(2, vec![entry_wire()]);
        assert!(super::invoke_op_162_live(handle_id, &duplicate).is_err());
        let read_after = sync_request(2, Vec::new());
        let after = match super::invoke_op_162_live(handle_id, &read_after) {
            Ok(value) => value,
            Err(failure) => panic!("read after failed: {}", failure.code),
        };
        assert_eq!(
            after.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::UNCHANGED
        );
        match after.high_result {
            sxb_protocol::OperationResultHighT::SxbOp162SyncCompanyCatalogResultV1(result) => {
                assert_eq!(result.catalog_entries.as_ref().map(Vec::len), Some(1));
            }
            _ => panic!("unexpected op162 result variant"),
        }
        let snapshot: Value =
            serde_json::from_str(&super::super::snapshot(handle_id)).expect("snapshot");
        let restore_request = super::super::committed_restore_request_from_snapshot(&snapshot)
            .expect("restore request");
        let restored: Value = serde_json::from_str(&super::super::restore(&restore_request))
            .expect("restore response");
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        let restored_handle = restored["handleId"].as_u64().expect("restored handle");
        let restored_sequence = restored["sequence"].as_u64().expect("restored sequence");
        let restored_read = match super::invoke_op_162_live(
            restored_handle,
            &sync_request(restored_sequence, Vec::new()),
        ) {
            Ok(value) => value,
            Err(failure) => panic!("restored read failed: {}", failure.code),
        };
        assert_eq!(
            restored_read.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::UNCHANGED
        );
        match restored_read.high_result {
            sxb_protocol::OperationResultHighT::SxbOp162SyncCompanyCatalogResultV1(result) => {
                assert_eq!(result.catalog_entries.as_ref().map(Vec::len), Some(1));
                assert_eq!(
                    result
                        .catalog_entries
                        .as_ref()
                        .and_then(|rows| rows.first()),
                    Some(&entry_wire())
                );
            }
            _ => panic!("unexpected restored op162 result variant"),
        }
        let _ = crate::dispatch_live_runtime_buffer_operation(
            restored_handle,
            crate::LIVE_BUFFER_OPERATION_CLOSE,
            "",
        );
        let _ = crate::dispatch_live_runtime_buffer_operation(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_CLOSE,
            "",
        );
    }
}
