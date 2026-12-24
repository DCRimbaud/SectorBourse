//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_commodities.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   对活动 runtime handle 分派 ABI v32 的商品预览、开仓、平仓、标记、到期和订单簿读取操作。
//!   请求必须通过严格的 generation/sequence 围栏，并以 handle 持有的产品目录和商品报价快照作为证据。
//!
//! 边界：
//!   调用方不能提供价格、合约乘数、合约对象或完整快照。ABI 只从已提交的 handle 状态派生合约、
//!   可执行价格和认证标记；任何变更都必须在 handle sequence 推进前验证完整 runtime 候选状态。
//!
//! 已知风险：
//!   商品报价是参考价格，不证明存在可执行深度。响应会暴露经济数值和合约身份，但不会泄露
//!   intent、command、policy 或来源哈希。
//!
//! 最近修改：2026-12-09 05:53:18 +08:00
//! SXB-RUST-FILE-HEADER:END

#[cfg(test)]
use super::{attach_observation, commit_candidate, guarded, parse_request, LiveHandleResponse};
use super::{
    commit_candidate_typed, fence, run_handle, runtime_failure, HandleEntry, LiveFailure,
    Observation,
};
use crate::live_protocol_result_models::{
    CommodityBookMarkModel, CommodityBookPositionModel, CommodityBookResultModel,
    CommodityCashContractViewModel, CommodityExpiryResultModel, CommodityExpirySettlementModel,
    CommodityFinalMarkModel, CommodityKeyViewModel, CommodityMarkResultModel,
    CommodityPositionMarkModel, CommodityTradePreviewResultModel, CommodityTradeResultModel,
};
use serde::Deserialize;
#[cfg(test)]
use serde_json::{json, Value};
use std::collections::BTreeSet;
use sxb_application::{
    CommodityMarketEvidenceV1, CommodityTradePreviewV1, LiveCommodityExpiryOutcomeV1,
};
use sxb_products::{
    commodity_notional, CommodityCashflowKindV1, CommodityContractV1, CommodityKeyV1,
    CommodityMutationStatusV1, CommodityPositionSideV1, CommoditySettlementMarkV1,
    CommodityTradeOutcomeV1,
};
use sxb_types::Quantity;

const COMMODITY_ABI_SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PreviewCommodityOrderRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    expected_day_id: u64,
    expected_tick: u64,
    expected_catalog_state_hash: String,
    expected_quote_state_hash: String,
    account_id: String,
    action: CommodityOrderActionDto,
    side: CommoditySideDto,
    quantity_units: i64,
    commodity_key: Option<CommodityKeyDto>,
    contract_instrument_id: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OpenCommodityPositionRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    expected_day_id: u64,
    expected_tick: u64,
    expected_catalog_state_hash: String,
    expected_quote_state_hash: String,
    request_id: String,
    account_id: String,
    commodity_key: CommodityKeyDto,
    side: CommoditySideDto,
    quantity_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CloseCommodityPositionRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    expected_day_id: u64,
    expected_tick: u64,
    expected_catalog_state_hash: String,
    expected_quote_state_hash: String,
    request_id: String,
    account_id: String,
    contract_instrument_id: String,
    side: CommoditySideDto,
    quantity_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarkCommodityContractsRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    expected_day_id: u64,
    expected_tick: u64,
    expected_catalog_state_hash: String,
    expected_quote_state_hash: String,
    contract_instrument_ids: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SettleCommodityExpiryRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    expected_day_id: u64,
    expected_tick: u64,
    expected_catalog_state_hash: String,
    expected_quote_state_hash: String,
    request_id: String,
    contract_instrument_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReadCommodityBookRequest {
    schema_version: u32,
    expected_generation: String,
    expected_sequence: u64,
    expected_day_id: u64,
    expected_tick: u64,
    expected_catalog_state_hash: String,
    expected_quote_state_hash: String,
    account_id: Option<String>,
    contract_instrument_id: Option<String>,
}

#[derive(Clone, Copy, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum CommodityOrderActionDto {
    Open,
    Close,
}

#[derive(Clone, Copy, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum CommoditySideDto {
    Long,
    Short,
}

impl CommoditySideDto {
    fn to_domain(self, observation: &Observation) -> Result<CommodityPositionSideV1, LiveFailure> {
        match self {
            Self::Long => Ok(CommodityPositionSideV1::Long),
            Self::Short => Err(LiveFailure::with_observation(
                "SXB-LIVE-COMMODITY-SIDE",
                observation.clone(),
            )
            .diagnostic_with("commodity cash trading supports LONG only")),
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityKeyDto {
    source_mod_id: String,
    commodity_id: String,
}

impl CommodityKeyDto {
    fn to_domain(&self, observation: &Observation) -> Result<CommodityKeyV1, LiveFailure> {
        CommodityKeyV1::new(self.source_mod_id.clone(), self.commodity_id.clone()).map_err(
            |error| {
                LiveFailure::with_observation("SXB-LIVE-COMMODITY-KEY", observation.clone())
                    .diagnostic_with(error.to_string())
            },
        )
    }
}

#[cfg(test)]
pub(crate) fn preview_commodity_order(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: PreviewCommodityOrderRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            let (catalog, quotes) = validate_commodity_fence(
                entry,
                &before,
                request.schema_version,
                &request.expected_generation,
                request.expected_sequence,
                request.expected_day_id,
                request.expected_tick,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            )?;
            let side = request.side.to_domain(&before)?;
            let quantity = quantity(request.quantity_units, &before)?;
            let evidence = CommodityMarketEvidenceV1::new(
                catalog,
                quotes,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            );
            let preview = match request.action {
                CommodityOrderActionDto::Open => {
                    if request.contract_instrument_id.is_some() {
                        return Err(request_failure(
                            &before,
                            "open preview cannot provide contractInstrumentId",
                        ));
                    }
                    let key = request
                        .commodity_key
                        .as_ref()
                        .ok_or_else(|| request_failure(&before, "commodityKey is required"))?
                        .to_domain(&before)?;
                    entry.committed.runtime.preview_commodity_open(
                        &request.account_id,
                        &key,
                        side,
                        quantity,
                        evidence,
                        entry.committed.market.view(),
                    )
                }
                CommodityOrderActionDto::Close => {
                    if request.commodity_key.is_some() {
                        return Err(request_failure(
                            &before,
                            "close preview cannot provide commodityKey",
                        ));
                    }
                    let contract = require_contract_for_account(
                        entry,
                        &request.account_id,
                        request.contract_instrument_id.as_deref().ok_or_else(|| {
                            request_failure(&before, "contractInstrumentId is required")
                        })?,
                        &before,
                    )?;
                    entry.committed.runtime.preview_commodity_close(
                        &request.account_id,
                        &contract,
                        side,
                        quantity,
                        evidence,
                        entry.committed.market.view(),
                    )
                }
            }
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            Ok((before, preview_json(&preview)))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "COMMODITY_ORDER_PREVIEWED",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn open_commodity_position(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: OpenCommodityPositionRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            let (catalog, quotes) = validate_commodity_fence(
                entry,
                &before,
                request.schema_version,
                &request.expected_generation,
                request.expected_sequence,
                request.expected_day_id,
                request.expected_tick,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            )?;
            let side = request.side.to_domain(&before)?;
            let quantity = quantity(request.quantity_units, &before)?;
            let key = request.commodity_key.to_domain(&before)?;
            let evidence = CommodityMarketEvidenceV1::new(
                catalog,
                quotes,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            );
            let mut candidate = entry.committed.runtime.clone();
            let outcome = candidate
                .open_commodity_contract(
                    &request.request_id,
                    &request.account_id,
                    &key,
                    side,
                    quantity,
                    evidence,
                    entry.committed.market.view(),
                )
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let contract = require_contract_in_runtime(
                &candidate,
                outcome.intent().contract_instrument_id(),
                &before,
            )?;
            finish_trade(handle_id, entry, candidate, before, outcome, &contract)
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn close_commodity_position(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: CloseCommodityPositionRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            let (catalog, quotes) = validate_commodity_fence(
                entry,
                &before,
                request.schema_version,
                &request.expected_generation,
                request.expected_sequence,
                request.expected_day_id,
                request.expected_tick,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            )?;
            let side = request.side.to_domain(&before)?;
            let quantity = quantity(request.quantity_units, &before)?;
            let contract = require_contract_for_account(
                entry,
                &request.account_id,
                &request.contract_instrument_id,
                &before,
            )?;
            let evidence = CommodityMarketEvidenceV1::new(
                catalog,
                quotes,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            );
            let mut candidate = entry.committed.runtime.clone();
            let outcome = candidate
                .close_commodity_contract(
                    &request.request_id,
                    &request.account_id,
                    &contract,
                    side,
                    quantity,
                    evidence,
                    entry.committed.market.view(),
                )
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            finish_trade(handle_id, entry, candidate, before, outcome, &contract)
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn mark_commodity_contracts(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: MarkCommodityContractsRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            let (catalog, quotes) = validate_commodity_fence(
                entry,
                &before,
                request.schema_version,
                &request.expected_generation,
                request.expected_sequence,
                request.expected_day_id,
                request.expected_tick,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            )?;
            let contract_ids =
                sorted_unique_contract_ids(&request.contract_instrument_ids, &before)?;
            let mut candidate = entry.committed.runtime.clone();
            let mut statuses = Vec::with_capacity(contract_ids.len());
            for (index, contract_id) in contract_ids.iter().enumerate() {
                let contract = require_open_contract(entry, contract_id, &before)?;
                let quote = quotes
                    .registry()
                    .quote(contract.commodity())
                    .ok_or_else(|| {
                        LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                            .diagnostic_with("commodity quote is unavailable")
                    })?;
                let mark = CommoditySettlementMarkV1::new(
                    format!("abi-commodity-mark-{}-{index}", before.tick),
                    contract.clone(),
                    before.day_id,
                    quote.mid(),
                    quote.tick(),
                    before.tick,
                    "sxb-abi-commodity-quote".to_owned(),
                    quote.source_hash().to_owned(),
                )
                .map_err(|error| product_failure("SXB-LIVE-COMMODITY-MARK", error, &before))?;
                let result = candidate
                    .mark_commodity_contract(
                        &contract,
                        mark,
                        CommodityMarketEvidenceV1::new(
                            catalog,
                            quotes,
                            &request.expected_catalog_state_hash,
                            &request.expected_quote_state_hash,
                        ),
                        entry.committed.market.view(),
                    )
                    .map_err(|error| runtime_failure(error, Some(before.clone())))?;
                statuses.push((contract_id.clone(), result.status()));
            }
            let status = combined_mark_status(&statuses, &before)?;
            let result = json!({
                "schemaVersion": COMMODITY_ABI_SCHEMA_VERSION,
                "status": mutation_status_name(status),
                "contractInstrumentIds": contract_ids,
            });
            if status == CommodityMutationStatusV1::Applied {
                commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "COMMODITY_CONTRACTS_MARKED",
                    result,
                    None,
                )
            } else {
                Ok(LiveHandleResponse::success(
                    "REPLAYED",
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

#[cfg(test)]
pub(crate) fn settle_commodity_expiry(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: SettleCommodityExpiryRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            let (catalog, quotes) = validate_commodity_fence(
                entry,
                &before,
                request.schema_version,
                &request.expected_generation,
                request.expected_sequence,
                request.expected_day_id,
                request.expected_tick,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            )?;
            require_contract_id(&request.contract_instrument_id, &before)?;
            let contract = require_any_contract(entry, &request.contract_instrument_id, &before)?;
            let existing_final_mark = entry
                .committed
                .runtime
                .commodity_contract_book()
                .expiries()
                .values()
                .find(|settlement| {
                    settlement.contract().contract_instrument_id() == request.contract_instrument_id
                })
                .map(|settlement| settlement.final_mark().clone());
            let final_mark = if let Some(mark) = existing_final_mark {
                mark
            } else {
                let quote = quotes
                    .registry()
                    .quote(contract.commodity())
                    .ok_or_else(|| {
                        LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                            .diagnostic_with("commodity expiry quote is unavailable")
                    })?;
                CommoditySettlementMarkV1::new(
                    format!("abi-commodity-expiry-mark-{}", before.tick),
                    contract.clone(),
                    contract.expiry_game_day(),
                    quote.mid(),
                    quote.tick(),
                    before.tick,
                    "sxb-abi-commodity-expiry".to_owned(),
                    quote.source_hash().to_owned(),
                )
                .map_err(|error| product_failure("SXB-LIVE-COMMODITY-MARK", error, &before))?
            };
            let mut candidate = entry.committed.runtime.clone();
            let outcome = candidate
                .expire_commodity_contract(
                    &request.request_id,
                    &contract,
                    &final_mark,
                    CommodityMarketEvidenceV1::new(
                        catalog,
                        quotes,
                        &request.expected_catalog_state_hash,
                        &request.expected_quote_state_hash,
                    ),
                    entry.committed.market.view(),
                )
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            let result = expiry_json(&outcome);
            if outcome.status() == CommodityMutationStatusV1::Applied {
                commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "COMMODITY_EXPIRY_SETTLED",
                    result,
                    None,
                )
            } else {
                Ok(LiveHandleResponse::success(
                    "REPLAYED",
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

#[cfg(test)]
pub(crate) fn read_commodity_book(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: ReadCommodityBookRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            validate_commodity_fence(
                entry,
                &before,
                request.schema_version,
                &request.expected_generation,
                request.expected_sequence,
                request.expected_day_id,
                request.expected_tick,
                &request.expected_catalog_state_hash,
                &request.expected_quote_state_hash,
            )?;
            if let Some(account_id) = request.account_id.as_deref() {
                if !entry.committed.runtime.account_ids().contains(account_id) {
                    return Err(request_failure(&before, "accountId is not registered"));
                }
            }
            if let Some(contract_id) = request.contract_instrument_id.as_deref() {
                require_contract_id(contract_id, &before)?;
            }
            let book = entry.committed.runtime.commodity_contract_book();
            let positions = book
                .positions()
                .values()
                .filter(|position| {
                    request
                        .account_id
                        .as_deref()
                        .is_none_or(|account| position.account_id() == account)
                        && request
                            .contract_instrument_id
                            .as_deref()
                            .is_none_or(|contract| {
                                position.contract().contract_instrument_id() == contract
                            })
                })
                .map(position_json)
                .collect::<Vec<_>>();
            let expiries = book
                .expiries()
                .values()
                .filter(|settlement| {
                    request
                        .account_id
                        .as_deref()
                        .is_none_or(|account| settlement.account_id() == account)
                        && request
                            .contract_instrument_id
                            .as_deref()
                            .is_none_or(|contract| {
                                settlement.contract().contract_instrument_id() == contract
                            })
                })
                .map(expiry_settlement_json)
                .collect::<Vec<_>>();
            let marks = book
                .marks()
                .values()
                .filter(|mark| {
                    request
                        .contract_instrument_id
                        .as_deref()
                        .is_none_or(|contract| mark.contract().contract_instrument_id() == contract)
                })
                .map(|mark| {
                    json!({
                        "contractInstrumentId": mark.contract().contract_instrument_id(),
                        "gameDay": mark.game_day(),
                        "priceRaw": mark.price().raw(),
                    })
                })
                .collect::<Vec<_>>();
            Ok((
                before,
                json!({
                    "schemaVersion": COMMODITY_ABI_SCHEMA_VERSION,
                    "positionCount": positions.len(),
                    "expiryCount": expiries.len(),
                    "positions": positions,
                    "expiries": expiries,
                    "marks": marks,
                }),
            ))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "COMMODITY_BOOK",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn op_045_preview_commodity_order_live_typed(
    handle_id: u64,
    request: PreviewCommodityOrderRequest,
) -> Result<(Observation, &'static str, CommodityTradePreviewResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        let (catalog, quotes) = validate_commodity_fence(
            entry,
            &before,
            request.schema_version,
            &request.expected_generation,
            request.expected_sequence,
            request.expected_day_id,
            request.expected_tick,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        )?;
        let side = request.side.to_domain(&before)?;
        let quantity = quantity(request.quantity_units, &before)?;
        let evidence = CommodityMarketEvidenceV1::new(
            catalog,
            quotes,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        );
        let preview = match request.action {
            CommodityOrderActionDto::Open => {
                if request.contract_instrument_id.is_some() {
                    return Err(request_failure(
                        &before,
                        "open preview cannot provide contractInstrumentId",
                    ));
                }
                let key = request
                    .commodity_key
                    .as_ref()
                    .ok_or_else(|| request_failure(&before, "commodityKey is required"))?
                    .to_domain(&before)?;
                entry.committed.runtime.preview_commodity_open(
                    &request.account_id,
                    &key,
                    side,
                    quantity,
                    evidence,
                    entry.committed.market.view(),
                )
            }
            CommodityOrderActionDto::Close => {
                if request.commodity_key.is_some() {
                    return Err(request_failure(
                        &before,
                        "close preview cannot provide commodityKey",
                    ));
                }
                let contract = require_contract_for_account(
                    entry,
                    &request.account_id,
                    request.contract_instrument_id.as_deref().ok_or_else(|| {
                        request_failure(&before, "contractInstrumentId is required")
                    })?,
                    &before,
                )?;
                entry.committed.runtime.preview_commodity_close(
                    &request.account_id,
                    &contract,
                    side,
                    quantity,
                    evidence,
                    entry.committed.market.view(),
                )
            }
        }
        .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        Ok((
            before,
            "COMMODITY_ORDER_PREVIEWED",
            trade_preview_model(&preview),
        ))
    })
}

fn op_046_open_commodity_position_live_typed(
    handle_id: u64,
    request: OpenCommodityPositionRequest,
) -> Result<(Observation, &'static str, CommodityTradeResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        let (catalog, quotes) = validate_commodity_fence(
            entry,
            &before,
            request.schema_version,
            &request.expected_generation,
            request.expected_sequence,
            request.expected_day_id,
            request.expected_tick,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        )?;
        let side = request.side.to_domain(&before)?;
        let quantity = quantity(request.quantity_units, &before)?;
        let key = request.commodity_key.to_domain(&before)?;
        let evidence = CommodityMarketEvidenceV1::new(
            catalog,
            quotes,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        );
        let mut candidate = entry.committed.runtime.clone();
        let outcome = candidate
            .open_commodity_contract(
                &request.request_id,
                &request.account_id,
                &key,
                side,
                quantity,
                evidence,
                entry.committed.market.view(),
            )
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let contract = require_contract_in_runtime(
            &candidate,
            outcome.intent().contract_instrument_id(),
            &before,
        )?;
        finish_trade_typed(handle_id, entry, candidate, before, outcome, &contract)
    })
}

fn op_047_close_commodity_position_live_typed(
    handle_id: u64,
    request: CloseCommodityPositionRequest,
) -> Result<(Observation, &'static str, CommodityTradeResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        let (catalog, quotes) = validate_commodity_fence(
            entry,
            &before,
            request.schema_version,
            &request.expected_generation,
            request.expected_sequence,
            request.expected_day_id,
            request.expected_tick,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        )?;
        let side = request.side.to_domain(&before)?;
        let quantity = quantity(request.quantity_units, &before)?;
        let contract = require_contract_for_account(
            entry,
            &request.account_id,
            &request.contract_instrument_id,
            &before,
        )?;
        let evidence = CommodityMarketEvidenceV1::new(
            catalog,
            quotes,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        );
        let mut candidate = entry.committed.runtime.clone();
        let outcome = candidate
            .close_commodity_contract(
                &request.request_id,
                &request.account_id,
                &contract,
                side,
                quantity,
                evidence,
                entry.committed.market.view(),
            )
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        finish_trade_typed(handle_id, entry, candidate, before, outcome, &contract)
    })
}

fn op_048_mark_commodity_contracts_live_typed(
    handle_id: u64,
    request: MarkCommodityContractsRequest,
) -> Result<(Observation, &'static str, CommodityMarkResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        let (catalog, quotes) = validate_commodity_fence(
            entry,
            &before,
            request.schema_version,
            &request.expected_generation,
            request.expected_sequence,
            request.expected_day_id,
            request.expected_tick,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        )?;
        let contract_ids = sorted_unique_contract_ids(&request.contract_instrument_ids, &before)?;
        let mut candidate = entry.committed.runtime.clone();
        let mut statuses = Vec::with_capacity(contract_ids.len());
        for (index, contract_id) in contract_ids.iter().enumerate() {
            let contract = require_open_contract(entry, contract_id, &before)?;
            let quote = quotes
                .registry()
                .quote(contract.commodity())
                .ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                        .diagnostic_with("commodity quote is unavailable")
                })?;
            let mark = CommoditySettlementMarkV1::new(
                format!("abi-commodity-mark-{}-{index}", before.tick),
                contract.clone(),
                before.day_id,
                quote.mid(),
                quote.tick(),
                before.tick,
                "sxb-abi-commodity-quote".to_owned(),
                quote.source_hash().to_owned(),
            )
            .map_err(|error| product_failure("SXB-LIVE-COMMODITY-MARK", error, &before))?;
            let result = candidate
                .mark_commodity_contract(
                    &contract,
                    mark,
                    CommodityMarketEvidenceV1::new(
                        catalog,
                        quotes,
                        &request.expected_catalog_state_hash,
                        &request.expected_quote_state_hash,
                    ),
                    entry.committed.market.view(),
                )
                .map_err(|error| runtime_failure(error, Some(before.clone())))?;
            statuses.push((contract_id.clone(), result.status()));
        }
        let status = combined_mark_status(&statuses, &before)?;
        let model = CommodityMarkResultModel {
            schema_version: COMMODITY_ABI_SCHEMA_VERSION,
            status: mutation_status_name(status).to_owned(),
            contract_instrument_ids: contract_ids,
        };
        if status == CommodityMutationStatusV1::Applied {
            commit_candidate_typed(
                handle_id,
                entry,
                candidate,
                before,
                "COMMODITY_CONTRACTS_MARKED",
                model,
            )
        } else {
            Ok((before, "REPLAYED", model))
        }
    })
}

fn op_049_settle_commodity_expiry_live_typed(
    handle_id: u64,
    request: SettleCommodityExpiryRequest,
) -> Result<(Observation, &'static str, CommodityExpiryResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        let (catalog, quotes) = validate_commodity_fence(
            entry,
            &before,
            request.schema_version,
            &request.expected_generation,
            request.expected_sequence,
            request.expected_day_id,
            request.expected_tick,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        )?;
        require_contract_id(&request.contract_instrument_id, &before)?;
        let contract = require_any_contract(entry, &request.contract_instrument_id, &before)?;
        let existing_final_mark = entry
            .committed
            .runtime
            .commodity_contract_book()
            .expiries()
            .values()
            .find(|settlement| {
                settlement.contract().contract_instrument_id() == request.contract_instrument_id
            })
            .map(|settlement| settlement.final_mark().clone());
        let final_mark = if let Some(mark) = existing_final_mark {
            mark
        } else {
            let quote = quotes
                .registry()
                .quote(contract.commodity())
                .ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                        .diagnostic_with("commodity expiry quote is unavailable")
                })?;
            CommoditySettlementMarkV1::new(
                format!("abi-commodity-expiry-mark-{}", before.tick),
                contract.clone(),
                contract.expiry_game_day(),
                quote.mid(),
                quote.tick(),
                before.tick,
                "sxb-abi-commodity-expiry".to_owned(),
                quote.source_hash().to_owned(),
            )
            .map_err(|error| product_failure("SXB-LIVE-COMMODITY-MARK", error, &before))?
        };
        let mut candidate = entry.committed.runtime.clone();
        let outcome = candidate
            .expire_commodity_contract(
                &request.request_id,
                &contract,
                &final_mark,
                CommodityMarketEvidenceV1::new(
                    catalog,
                    quotes,
                    &request.expected_catalog_state_hash,
                    &request.expected_quote_state_hash,
                ),
                entry.committed.market.view(),
            )
            .map_err(|error| runtime_failure(error, Some(before.clone())))?;
        let model = expiry_model(&outcome);
        if outcome.status() == CommodityMutationStatusV1::Applied {
            commit_candidate_typed(
                handle_id,
                entry,
                candidate,
                before,
                "COMMODITY_EXPIRY_SETTLED",
                model,
            )
        } else {
            Ok((before, "REPLAYED", model))
        }
    })
}

fn op_050_read_commodity_book_live_typed(
    handle_id: u64,
    request: ReadCommodityBookRequest,
) -> Result<(Observation, &'static str, CommodityBookResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        validate_commodity_fence(
            entry,
            &before,
            request.schema_version,
            &request.expected_generation,
            request.expected_sequence,
            request.expected_day_id,
            request.expected_tick,
            &request.expected_catalog_state_hash,
            &request.expected_quote_state_hash,
        )?;
        if let Some(account_id) = request.account_id.as_deref() {
            if !entry.committed.runtime.account_ids().contains(account_id) {
                return Err(request_failure(&before, "accountId is not registered"));
            }
        }
        if let Some(contract_id) = request.contract_instrument_id.as_deref() {
            require_contract_id(contract_id, &before)?;
        }
        let book = entry.committed.runtime.commodity_contract_book();
        let positions = book
            .positions()
            .values()
            .filter(|position| {
                request
                    .account_id
                    .as_deref()
                    .is_none_or(|account| position.account_id() == account)
                    && request
                        .contract_instrument_id
                        .as_deref()
                        .is_none_or(|contract| {
                            position.contract().contract_instrument_id() == contract
                        })
            })
            .map(position_model)
            .collect::<Vec<_>>();
        let expiries = book
            .expiries()
            .values()
            .filter(|settlement| {
                request
                    .account_id
                    .as_deref()
                    .is_none_or(|account| settlement.account_id() == account)
                    && request
                        .contract_instrument_id
                        .as_deref()
                        .is_none_or(|contract| {
                            settlement.contract().contract_instrument_id() == contract
                        })
            })
            .map(expiry_settlement_model)
            .collect::<Vec<_>>();
        let marks = book
            .marks()
            .values()
            .filter(|mark| {
                request
                    .contract_instrument_id
                    .as_deref()
                    .is_none_or(|contract| mark.contract().contract_instrument_id() == contract)
            })
            .map(|mark| CommodityBookMarkModel {
                contract_instrument_id: mark.contract().contract_instrument_id().to_owned(),
                game_day: mark.game_day(),
                price_raw: mark.price().raw(),
            })
            .collect::<Vec<_>>();
        let position_count = u64::try_from(positions.len()).unwrap_or(u64::MAX);
        let expiry_count = u64::try_from(expiries.len()).unwrap_or(u64::MAX);
        Ok((
            before,
            "COMMODITY_BOOK",
            CommodityBookResultModel {
                schema_version: COMMODITY_ABI_SCHEMA_VERSION,
                position_count,
                expiry_count,
                positions,
                expiries,
                marks,
            },
        ))
    })
}

fn finish_trade_typed(
    handle_id: u64,
    entry: &mut HandleEntry,
    candidate: sxb_application::LiveCashStockRuntimeV1,
    before: Observation,
    outcome: CommodityTradeOutcomeV1,
    contract: &CommodityContractV1,
) -> Result<(Observation, &'static str, CommodityTradeResultModel), LiveFailure> {
    let kind = outcome.intent().kind();
    let applied_status = match kind {
        CommodityCashflowKindV1::Open => "COMMODITY_POSITION_OPENED",
        CommodityCashflowKindV1::Close => "COMMODITY_POSITION_CLOSED",
        CommodityCashflowKindV1::Expiry => {
            return Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)
                .diagnostic_with("commodity trade helper received an expiry intent"));
        }
    };
    let model = trade_model(kind, &outcome, contract, &before)?;
    if outcome.status() == CommodityMutationStatusV1::Applied {
        commit_candidate_typed(handle_id, entry, candidate, before, applied_status, model)
    } else {
        Ok((before, "REPLAYED", model))
    }
}

#[allow(clippy::too_many_arguments)]
fn validate_commodity_fence<'a>(
    entry: &'a HandleEntry,
    observation: &Observation,
    schema_version: u32,
    expected_generation: &str,
    expected_sequence: u64,
    expected_day_id: u64,
    expected_tick: u64,
    expected_catalog_state_hash: &str,
    expected_quote_state_hash: &str,
) -> Result<
    (
        &'a sxb_products::ProductCatalogSnapshotV1,
        &'a sxb_products::CommodityQuoteSnapshotV1,
    ),
    LiveFailure,
> {
    if schema_version != COMMODITY_ABI_SCHEMA_VERSION {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-COMMODITY-SCHEMA",
            observation.clone(),
        ));
    }
    fence(entry, expected_generation, expected_sequence, observation)?;
    if observation.day_id != expected_day_id || observation.tick != expected_tick {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-COMMODITY-TIME", observation.clone())
                .diagnostic_with("commodity request day/tick fence does not match the handle"),
        );
    }
    let catalog = entry.committed.product_catalog.as_ref().ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", observation.clone())
            .diagnostic_with("product catalog is unavailable")
    })?;
    let quotes = entry.committed.product_quotes.as_ref().ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", observation.clone())
            .diagnostic_with("product quotes are unavailable")
    })?;
    if catalog.snapshot.state_hash() != expected_catalog_state_hash {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-PRODUCT-QUOTE-CATALOG",
            observation.clone(),
        )
        .diagnostic_with("catalog state hash does not match the handle"));
    }
    if quotes.snapshot.registry().state_hash() != expected_quote_state_hash {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", observation.clone())
                .diagnostic_with("quote state hash does not match the handle"),
        );
    }
    Ok((&catalog.snapshot, &quotes.snapshot))
}

#[cfg(test)]
fn finish_trade(
    handle_id: u64,
    entry: &mut HandleEntry,
    candidate: sxb_application::LiveCashStockRuntimeV1,
    before: Observation,
    outcome: CommodityTradeOutcomeV1,
    contract: &CommodityContractV1,
) -> Result<LiveHandleResponse, LiveFailure> {
    let kind = outcome.intent().kind();
    let applied_status = match kind {
        CommodityCashflowKindV1::Open => "COMMODITY_POSITION_OPENED",
        CommodityCashflowKindV1::Close => "COMMODITY_POSITION_CLOSED",
        CommodityCashflowKindV1::Expiry => {
            return Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)
                .diagnostic_with("commodity trade helper received an expiry intent"));
        }
    };
    let result = trade_json(kind, &outcome, contract, &before)?;
    if outcome.status() == CommodityMutationStatusV1::Applied {
        commit_candidate(
            handle_id,
            entry,
            candidate,
            before,
            applied_status,
            result,
            None,
        )
    } else {
        Ok(LiveHandleResponse::success(
            "REPLAYED",
            handle_id,
            before,
            Some(result),
            None,
        ))
    }
}

fn require_contract_for_account(
    entry: &HandleEntry,
    account_id: &str,
    contract_instrument_id: &str,
    observation: &Observation,
) -> Result<CommodityContractV1, LiveFailure> {
    require_contract_id(contract_instrument_id, observation)?;
    entry
        .committed
        .runtime
        .commodity_contract_book()
        .positions()
        .values()
        .find(|position| {
            position.account_id() == account_id
                && position.contract().contract_instrument_id() == contract_instrument_id
        })
        .map(|position| position.contract().clone())
        .ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-COMMODITY-CONTRACT", observation.clone())
                .diagnostic_with("account has no open position in the requested contract")
        })
}

fn require_open_contract(
    entry: &HandleEntry,
    contract_instrument_id: &str,
    observation: &Observation,
) -> Result<CommodityContractV1, LiveFailure> {
    require_contract_id(contract_instrument_id, observation)?;
    entry
        .committed
        .runtime
        .commodity_contract_book()
        .positions()
        .values()
        .find(|position| position.contract().contract_instrument_id() == contract_instrument_id)
        .map(|position| position.contract().clone())
        .ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-COMMODITY-CONTRACT", observation.clone())
                .diagnostic_with("requested commodity contract has no open position")
        })
}

fn require_contract_in_runtime(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    contract_instrument_id: &str,
    observation: &Observation,
) -> Result<CommodityContractV1, LiveFailure> {
    runtime
        .commodity_contract_book()
        .positions()
        .values()
        .find(|position| position.contract().contract_instrument_id() == contract_instrument_id)
        .map(|position| position.contract().clone())
        .ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-COMMODITY-CONTRACT", observation.clone())
                .diagnostic_with("runtime commodity contract is unavailable")
        })
}

fn require_any_contract(
    entry: &HandleEntry,
    contract_instrument_id: &str,
    observation: &Observation,
) -> Result<CommodityContractV1, LiveFailure> {
    require_contract_id(contract_instrument_id, observation)?;
    let book = entry.committed.runtime.commodity_contract_book();
    book.positions()
        .values()
        .find(|position| position.contract().contract_instrument_id() == contract_instrument_id)
        .map(|position| position.contract().clone())
        .or_else(|| {
            book.expiries()
                .values()
                .find(|settlement| {
                    settlement.contract().contract_instrument_id() == contract_instrument_id
                })
                .map(|settlement| settlement.contract().clone())
        })
        .ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-COMMODITY-CONTRACT", observation.clone())
                .diagnostic_with("requested commodity contract is unknown")
        })
}

fn sorted_unique_contract_ids(
    values: &[String],
    observation: &Observation,
) -> Result<Vec<String>, LiveFailure> {
    if values.is_empty() {
        return Err(request_failure(
            observation,
            "contractInstrumentIds count is invalid",
        ));
    }
    let mut unique = BTreeSet::new();
    for value in values {
        require_contract_id(value, observation)?;
        if !unique.insert(value.clone()) {
            return Err(request_failure(
                observation,
                "contractInstrumentIds contains a duplicate",
            ));
        }
    }
    let sorted = unique.into_iter().collect::<Vec<_>>();
    if sorted.as_slice() != values {
        return Err(request_failure(
            observation,
            "contractInstrumentIds must be sorted",
        ));
    }
    Ok(sorted)
}

fn quantity(units: i64, observation: &Observation) -> Result<Quantity, LiveFailure> {
    Quantity::from_units(units).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-COMMODITY-QUANTITY", observation.clone())
            .diagnostic_with(error.to_string())
    })
}

fn require_contract_id(value: &str, observation: &Observation) -> Result<(), LiveFailure> {
    if value.is_empty()
        || value.len() > 160
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(request_failure(
            observation,
            "contractInstrumentId must be bounded visible ASCII",
        ));
    }
    Ok(())
}

fn combined_mark_status(
    statuses: &[(String, CommodityMutationStatusV1)],
    observation: &Observation,
) -> Result<CommodityMutationStatusV1, LiveFailure> {
    let first = statuses
        .first()
        .map(|(_, status)| *status)
        .ok_or_else(|| request_failure(observation, "mark contract list is empty"))?;
    if statuses.iter().any(|(_, status)| *status != first) {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-RECOVERY-REQUIRED",
            observation.clone(),
        )
        .diagnostic_with("commodity mark replay status is mixed"));
    }
    Ok(first)
}

#[cfg(test)]
fn preview_json(preview: &CommodityTradePreviewV1) -> Value {
    serde_json::to_value(trade_preview_model(preview)).unwrap_or(Value::Null)
}

fn trade_preview_model(preview: &CommodityTradePreviewV1) -> CommodityTradePreviewResultModel {
    CommodityTradePreviewResultModel {
        schema_version: COMMODITY_ABI_SCHEMA_VERSION,
        kind: cashflow_kind_name(preview.kind()).to_owned(),
        account_id: preview.account_id().to_owned(),
        contract: cash_contract_model(preview.contract()),
        side: preview.side().persisted_name().to_owned(),
        quantity_units: preview.quantity().units(),
        price_raw: preview.price().raw(),
        notional_minor_units: preview.notional().minor_units(),
        fee_minor_units: preview.fee().minor_units(),
        margin_delta_minor_units: preview.margin_delta().minor_units(),
        realized_pnl_minor_units: preview.realized_pnl().minor_units(),
        cash_delta_minor_units: preview.cash_delta().minor_units(),
        available_cash_minor_units: preview.available_cash().minor_units(),
        required_cash_minor_units: preview.required_cash().minor_units(),
        sufficient_cash: preview.has_sufficient_cash(),
    }
}

#[cfg(test)]
fn trade_json(
    kind: CommodityCashflowKindV1,
    outcome: &CommodityTradeOutcomeV1,
    contract: &CommodityContractV1,
    observation: &Observation,
) -> Result<Value, LiveFailure> {
    serde_json::to_value(trade_model(kind, outcome, contract, observation)?).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-SERIALIZE", observation.clone())
            .diagnostic_with(error.to_string())
    })
}

fn trade_model(
    kind: CommodityCashflowKindV1,
    outcome: &CommodityTradeOutcomeV1,
    contract: &CommodityContractV1,
    observation: &Observation,
) -> Result<CommodityTradeResultModel, LiveFailure> {
    let intent = outcome.intent();
    let notional = commodity_notional(
        intent.price(),
        intent.quantity(),
        contract.multiplier_units(),
    )
    .map_err(|error| product_failure("SXB-LIVE-COMMODITY", error, observation))?;
    Ok(CommodityTradeResultModel {
        schema_version: COMMODITY_ABI_SCHEMA_VERSION,
        status: mutation_status_name(outcome.status()).to_owned(),
        kind: cashflow_kind_name(kind).to_owned(),
        account_id: intent.account_id().to_owned(),
        contract: cash_contract_model(contract),
        side: intent.side().persisted_name().to_owned(),
        quantity_units: intent.quantity().units(),
        price_raw: intent.price().raw(),
        notional_minor_units: notional.minor_units(),
        fee_minor_units: intent.fee().minor_units(),
        margin_delta_minor_units: intent.margin_delta().minor_units(),
        realized_pnl_minor_units: intent.realized_pnl().minor_units(),
        cash_delta_minor_units: intent.cash_delta().minor_units(),
    })
}

fn commodity_key_model(key: &CommodityKeyV1) -> CommodityKeyViewModel {
    CommodityKeyViewModel {
        source_mod_id: key.source_mod_id().to_owned(),
        commodity_id: key.commodity_id().to_owned(),
    }
}

fn cash_contract_model(contract: &CommodityContractV1) -> CommodityCashContractViewModel {
    CommodityCashContractViewModel {
        contract_instrument_id: contract.contract_instrument_id().to_owned(),
        commodity: commodity_key_model(contract.commodity()),
        last_trade_game_day: contract.last_trade_game_day(),
        expiry_game_day: contract.expiry_game_day(),
        multiplier_units: contract.multiplier_units().units(),
    }
}

#[cfg(test)]
fn position_json(position: &sxb_products::CommodityContractPositionV1) -> Value {
    serde_json::to_value(position_model(position)).unwrap_or(Value::Null)
}

fn position_model(
    position: &sxb_products::CommodityContractPositionV1,
) -> CommodityBookPositionModel {
    CommodityBookPositionModel {
        account_id: position.account_id().to_owned(),
        contract: cash_contract_model(position.contract()),
        side: position.side().persisted_name().to_owned(),
        quantity_units: position.quantity().units(),
        entry_price_raw: position.entry_price().raw(),
        opened_game_day: position.opened_game_day(),
        initial_margin_minor_units: position.initial_margin().minor_units(),
        maintenance_margin_minor_units: position.maintenance_margin().minor_units(),
        last_mark: position.last_mark().map(|mark| CommodityPositionMarkModel {
            game_day: mark.game_day(),
            price_raw: mark.price().raw(),
            unrealized_pnl_minor_units: mark.unrealized_pnl().minor_units(),
        }),
    }
}

#[cfg(test)]
fn expiry_json(outcome: &LiveCommodityExpiryOutcomeV1) -> Value {
    serde_json::to_value(expiry_model(outcome)).unwrap_or(Value::Null)
}

fn expiry_model(outcome: &LiveCommodityExpiryOutcomeV1) -> CommodityExpiryResultModel {
    CommodityExpiryResultModel {
        schema_version: COMMODITY_ABI_SCHEMA_VERSION,
        status: mutation_status_name(outcome.status()).to_owned(),
        settlements: outcome
            .settlements()
            .iter()
            .map(expiry_settlement_model)
            .collect(),
    }
}

#[cfg(test)]
fn expiry_settlement_json(settlement: &sxb_products::CommodityExpirySettlementV1) -> Value {
    serde_json::to_value(expiry_settlement_model(settlement)).unwrap_or(Value::Null)
}

fn expiry_settlement_model(
    settlement: &sxb_products::CommodityExpirySettlementV1,
) -> CommodityExpirySettlementModel {
    let mark = settlement.final_mark();
    CommodityExpirySettlementModel {
        account_id: settlement.account_id().to_owned(),
        contract: cash_contract_model(settlement.contract()),
        game_day: settlement.game_day(),
        long_quantity_units: settlement.long_quantity().units(),
        short_quantity_units: settlement.short_quantity().units(),
        cash_delta_minor_units: settlement.cash_delta().minor_units(),
        margin_release_minor_units: settlement.margin_release().minor_units(),
        realized_pnl_minor_units: settlement.realized_pnl().minor_units(),
        final_mark: Some(CommodityFinalMarkModel {
            game_day: mark.game_day(),
            price_raw: mark.price().raw(),
            certified_at_tick: mark.certified_at_tick(),
        }),
    }
}

fn cashflow_kind_name(kind: CommodityCashflowKindV1) -> &'static str {
    kind.persisted_name()
}

fn mutation_status_name(status: CommodityMutationStatusV1) -> &'static str {
    status.persisted_name()
}

fn request_failure(observation: &Observation, diagnostic: impl Into<String>) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-COMMODITY-REQUEST", observation.clone())
        .diagnostic_with(diagnostic)
}

fn product_failure(
    code: &'static str,
    error: impl std::fmt::Display,
    observation: &Observation,
) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone()).diagnostic_with(error.to_string())
}

// @sxb-wire-bindings-begin live_runtime_commodities.rs
#[path = "wire_generated/live_runtime_commodities.rs"]
mod _sxb_wire_generated_live_runtime_commodities;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_commodities::*;
// @sxb-wire-bindings-end live_runtime_commodities.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        dispatch_live_runtime_buffer_operation, LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION,
        LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG,
        LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS,
        LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES,
        LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
        LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER, LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK,
        LIVE_BUFFER_OPERATION_RESTORE, LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY,
    };
    use sxb_application::{
        advance_live_market_session, LiveMarketAdvancePlanV1, LiveMarketSideDomainStateV1,
        LiveRuntimeError,
    };
    use sxb_market::{
        MarketClockTargetV1, MarketDayOpenFactsV1, MarketDayOpenLaneFactsV1,
        MarketDayOpenLaneInputV1,
    };
    use sxb_products::{
        encode_product_catalog_binary, CommodityListingPolicyV1, CommodityObservationV1,
        CommodityRegistryV1, ExchangeVenuePolicyV1, ProductCatalogV1,
    };
    const LEGACY_V8_SNAPSHOT: &str =
        include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");

    struct Fixture {
        handle_id: u64,
        generation: String,
        sequence: u64,
        catalog_state_hash: String,
        quote_state_hash: String,
    }

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn dispatch(
        handle_id: u64,
        operation: i32,
        request: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let output = dispatch_live_runtime_buffer_operation(handle_id, operation, request)
            .map_err(|status| format!("buffer status {status}"))?;
        response(&output)
    }

    fn initialize() -> Result<Value, Box<dyn std::error::Error>> {
        response(&super::super::initialize_test_fixture())
    }

    fn catalog_snapshot() -> Result<Vec<u8>, Box<dyn std::error::Error>> {
        let policy =
            CommodityListingPolicyV1::new("commodity-listing-test".to_owned(), 1, 1, 1, 1, 1)?;
        let venue =
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?;
        let mut registry = CommodityRegistryV1::new(policy, venue);
        registry.observe(CommodityObservationV1::new(
            CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?,
            0,
            0,
            1,
            1,
            1,
            1,
            1,
            true,
            true,
            false,
            false,
            false,
            false,
        )?)?;
        Ok(encode_product_catalog_binary(&ProductCatalogV1::new(
            registry,
            Vec::new(),
        )?)?)
    }

    fn setup() -> Result<Fixture, Box<dyn std::error::Error>> {
        let initialized = initialize()?;
        let handle_id = initialized["handleId"]
            .as_u64()
            .ok_or("handleId is missing")?;
        let generation = initialized["generation"]
            .as_str()
            .ok_or("generation is missing")?
            .to_owned();
        let catalog = catalog_snapshot()?;
        let installed = dispatch(
            handle_id,
            LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 0,
                "catalogSnapshot": catalog,
            })
            .to_string(),
        )?;
        assert_eq!(installed["status"], "PRODUCT_CATALOG_INSTALLED");
        let catalog_state_hash = installed["result"]["catalogStateHash"]
            .as_str()
            .ok_or("catalog state hash is missing")?
            .to_owned();
        let observed = dispatch(
            handle_id,
            LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 1,
                "catalogStateHash": catalog_state_hash,
                "observations": [{
                    "marketId": "market-a",
                    "key": {"sourceModId": "vanilla", "commodityId": "ore"},
                    "gameDay": 1,
                    "tick": 0,
                    "supplyPriceRaw": 12000,
                    "demandPriceRaw": 10000,
                    "supplyUnits": 20,
                    "demandUnits": 20
                }]
            })
            .to_string(),
        )?;
        assert_eq!(observed["status"], "PRODUCT_QUOTES_UPDATED");
        let quote_state_hash = observed["result"]["quoteStateHash"]
            .as_str()
            .ok_or("quote state hash is missing")?
            .to_owned();
        Ok(Fixture {
            handle_id,
            generation,
            sequence: 2,
            catalog_state_hash,
            quote_state_hash,
        })
    }

    fn fenced(fixture: &Fixture, sequence: u64) -> Value {
        json!({
            "schemaVersion": 1,
            "expectedGeneration": fixture.generation,
            "expectedSequence": sequence,
            "expectedDayId": 1,
            "expectedTick": 0,
            "expectedCatalogStateHash": fixture.catalog_state_hash,
            "expectedQuoteStateHash": fixture.quote_state_hash,
        })
    }

    fn preview_request(fixture: &Fixture, side: &str) -> Value {
        let mut request = fenced(fixture, fixture.sequence);
        request["accountId"] = json!("acct-alpha");
        request["action"] = json!("OPEN");
        request["side"] = json!(side);
        request["quantityUnits"] = json!(1);
        request["commodityKey"] = json!({"sourceModId": "vanilla", "commodityId": "ore"});
        request
    }

    fn open_request(fixture: &Fixture, sequence: u64, request_id: &str, side: &str) -> Value {
        let mut request = fenced(fixture, sequence);
        request["requestId"] = json!(request_id);
        request["accountId"] = json!("acct-alpha");
        request["commodityKey"] = json!({"sourceModId": "vanilla", "commodityId": "ore"});
        request["side"] = json!(side);
        request["quantityUnits"] = json!(1);
        request
    }

    fn close_request(
        fixture: &Fixture,
        sequence: u64,
        request_id: &str,
        contract_id: &str,
    ) -> Value {
        let mut request = fenced(fixture, sequence);
        request["requestId"] = json!(request_id);
        request["accountId"] = json!("acct-alpha");
        request["contractInstrumentId"] = json!(contract_id);
        request["side"] = json!("LONG");
        request["quantityUnits"] = json!(1);
        request
    }

    fn read_request(fixture: &Fixture, sequence: u64) -> Value {
        fenced(fixture, sequence)
    }

    fn contract_id(open: &Value) -> Result<&str, Box<dyn std::error::Error>> {
        open["result"]["contract"]["contractInstrumentId"]
            .as_str()
            .ok_or_else(|| "contractInstrumentId is missing".into())
    }

    fn assert_no_internal_hash_fields(value: &Value) {
        match value {
            Value::Object(object) => {
                for (key, value) in object {
                    let normalized = key.to_ascii_lowercase();
                    assert!(
                        !normalized.contains("hash")
                            && !normalized.contains("intentid")
                            && !normalized.contains("positionid")
                            && !normalized.contains("reservationid")
                            && !normalized.contains("settlementid"),
                        "sensitive result field leaked: {key}"
                    );
                    assert_no_internal_hash_fields(value);
                }
            }
            Value::Array(values) => {
                for value in values {
                    assert_no_internal_hash_fields(value);
                }
            }
            _ => {}
        }
    }

    fn close_handle(handle_id: u64) -> Result<(), Box<dyn std::error::Error>> {
        let closed = dispatch(handle_id, 8, "")?;
        assert_eq!(closed["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn request_parser_rejects_missing_unknown_and_duplicate_fields(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let fixture = setup()?;
        let request = open_request(&fixture, fixture.sequence, "strict-open", "LONG");
        let source = request.to_string();
        assert!(super::super::parse_request::<OpenCommodityPositionRequest>(&source).is_ok());

        let mut missing = request.clone();
        missing
            .as_object_mut()
            .ok_or("request is not an object")?
            .remove("expectedTick");
        assert!(
            super::super::parse_request::<OpenCommodityPositionRequest>(&missing.to_string())
                .is_err()
        );

        let mut unknown = request.clone();
        unknown["unexpected"] = json!(true);
        assert!(
            super::super::parse_request::<OpenCommodityPositionRequest>(&unknown.to_string())
                .is_err()
        );

        let duplicate = source.replacen(
            "\"schemaVersion\":1",
            "\"schemaVersion\":1,\"schemaVersion\":1",
            1,
        );
        assert!(super::super::parse_request::<OpenCommodityPositionRequest>(&duplicate).is_err());
        close_handle(fixture.handle_id)?;
        Ok(())
    }

    #[test]
    fn typed_open_mark_close_preview_and_read_dispatch() -> Result<(), Box<dyn std::error::Error>> {
        let mut fixture = setup()?;
        let preview = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER,
            &preview_request(&fixture, "LONG").to_string(),
        )?;
        assert_eq!(preview["status"], "COMMODITY_ORDER_PREVIEWED");
        assert_eq!(preview["sequence"], 2);
        assert_eq!(preview["result"]["kind"], "OPEN");
        assert_no_internal_hash_fields(&preview["result"]);

        let opened = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
            &open_request(&fixture, 2, "abi-open-1", "LONG").to_string(),
        )?;
        assert_eq!(opened["status"], "COMMODITY_POSITION_OPENED");
        assert_eq!(opened["sequence"], 3);
        let contract_id = contract_id(&opened)?.to_owned();
        assert!(opened["result"].get("intentHash").is_none());
        assert!(opened["result"].get("commandHash").is_none());
        assert!(opened["result"].get("marginPolicyHash").is_none());
        assert_no_internal_hash_fields(&opened["result"]);
        fixture.sequence = 3;

        let close_preview = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": fixture.generation,
                "expectedSequence": 3,
                "expectedDayId": 1,
                "expectedTick": 0,
                "expectedCatalogStateHash": fixture.catalog_state_hash,
                "expectedQuoteStateHash": fixture.quote_state_hash,
                "accountId": "acct-alpha",
                "action": "CLOSE",
                "side": "LONG",
                "quantityUnits": 1,
                "contractInstrumentId": contract_id,
            })
            .to_string(),
        )?;
        assert_eq!(close_preview["status"], "COMMODITY_ORDER_PREVIEWED");
        assert_eq!(close_preview["sequence"], 3);
        assert_eq!(close_preview["result"]["kind"], "CLOSE");
        assert_no_internal_hash_fields(&close_preview["result"]);

        let marked = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": fixture.generation,
                "expectedSequence": 3,
                "expectedDayId": 1,
                "expectedTick": 0,
                "expectedCatalogStateHash": fixture.catalog_state_hash,
                "expectedQuoteStateHash": fixture.quote_state_hash,
                "contractInstrumentIds": [contract_id],
            })
            .to_string(),
        )?;
        assert_eq!(marked["status"], "COMMODITY_CONTRACTS_MARKED");
        assert_eq!(marked["sequence"], 4);
        assert_no_internal_hash_fields(&marked["result"]);

        let closed = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION,
            &close_request(&fixture, 4, "abi-close-1", &contract_id).to_string(),
        )?;
        assert_eq!(closed["status"], "COMMODITY_POSITION_CLOSED");
        assert_eq!(closed["sequence"], 5);
        assert_no_internal_hash_fields(&closed["result"]);

        let read = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK,
            &read_request(&fixture, 5).to_string(),
        )?;
        assert_eq!(read["status"], "COMMODITY_BOOK");
        assert_eq!(read["sequence"], 5);
        assert_eq!(read["result"]["positionCount"], 0);
        assert_no_internal_hash_fields(&read["result"]);
        close_handle(fixture.handle_id)?;
        Ok(())
    }

    #[test]
    fn commodity_fence_short_and_duplicate_mark_ids_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let fixture = setup()?;
        let mut wrong_sequence = open_request(&fixture, fixture.sequence, "fence-seq", "LONG");
        wrong_sequence["expectedSequence"] = json!(99);
        assert_eq!(
            dispatch(
                fixture.handle_id,
                LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
                &wrong_sequence.to_string(),
            )?["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );

        let mut wrong_time = open_request(&fixture, fixture.sequence, "fence-time", "LONG");
        wrong_time["expectedTick"] = json!(1);
        assert_eq!(
            dispatch(
                fixture.handle_id,
                LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
                &wrong_time.to_string(),
            )?["diagnosticCode"],
            "SXB-LIVE-COMMODITY-TIME"
        );

        let mut wrong_catalog = open_request(&fixture, fixture.sequence, "fence-catalog", "LONG");
        wrong_catalog["expectedCatalogStateHash"] = json!("0".repeat(64));
        assert_eq!(
            dispatch(
                fixture.handle_id,
                LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
                &wrong_catalog.to_string(),
            )?["diagnosticCode"],
            "SXB-LIVE-PRODUCT-QUOTE-CATALOG"
        );

        let mut wrong_quote = open_request(&fixture, fixture.sequence, "fence-quote", "LONG");
        wrong_quote["expectedQuoteStateHash"] = json!("0".repeat(64));
        assert_eq!(
            dispatch(
                fixture.handle_id,
                LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
                &wrong_quote.to_string(),
            )?["diagnosticCode"],
            "SXB-LIVE-PRODUCT-QUOTE"
        );

        assert_eq!(
            dispatch(
                fixture.handle_id,
                LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
                &open_request(&fixture, fixture.sequence, "fence-short", "SHORT").to_string(),
            )?["diagnosticCode"],
            "SXB-LIVE-COMMODITY-SIDE"
        );

        let duplicate_marks = json!({
            "schemaVersion": 1,
            "expectedGeneration": fixture.generation,
            "expectedSequence": fixture.sequence,
            "expectedDayId": 1,
            "expectedTick": 0,
            "expectedCatalogStateHash": fixture.catalog_state_hash,
            "expectedQuoteStateHash": fixture.quote_state_hash,
            "contractInstrumentIds": ["commodity-a", "commodity-a"],
        });
        assert_eq!(
            dispatch(
                fixture.handle_id,
                LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS,
                &duplicate_marks.to_string(),
            )?["diagnosticCode"],
            "SXB-LIVE-COMMODITY-REQUEST"
        );
        close_handle(fixture.handle_id)?;
        Ok(())
    }

    fn advance_runtime_to_expiry(handle_id: u64) -> Result<(), Box<dyn std::error::Error>> {
        super::super::run_handle(handle_id, |entry| {
            let mut index = 0_u64;
            while entry.committed.market.clock().day_id() < 30 {
                let clock = entry.committed.market.clock();
                let day_id = clock.day_id();
                let local_tick = clock.local_tick();
                let ticks_per_day = clock.ticks_per_day();
                let next_local = local_tick.checked_add(1).ok_or_else(|| {
                    LiveFailure::diagnostic("SXB-LIVE-TEST", "local tick overflow")
                })?;
                let (target, day_open_facts) = if next_local < ticks_per_day {
                    (
                        MarketClockTargetV1::new(day_id, next_local).map_err(|error| {
                            LiveFailure::diagnostic("SXB-LIVE-TEST", error.to_string())
                        })?,
                        std::collections::BTreeMap::new(),
                    )
                } else {
                    let next_day = day_id
                        .checked_add(1)
                        .ok_or_else(|| LiveFailure::diagnostic("SXB-LIVE-TEST", "day overflow"))?;
                    let mut lanes = std::collections::BTreeMap::new();
                    for (instrument_id, lane) in clock.lanes().markets() {
                        let snapshot = lane.snapshot();
                        let day_state = lane.day_state();
                        let input = MarketDayOpenLaneInputV1 {
                            instrument_id: instrument_id.clone(),
                            reference_price: snapshot.clean_mark(),
                            spread_bps: snapshot.spread_bps(),
                            effective_spread_bps: snapshot.effective_spread_bps(),
                            base_volume_at_open: snapshot.base_volume_at_open(),
                            tick_budgets: day_state.tick_budget().to_vec(),
                            liquidity_policy_version: snapshot.liquidity_policy_version(),
                            liquidity_policy_hash: snapshot.liquidity_policy_hash().to_owned(),
                            tick_allocation_policy_version: day_state
                                .tick_allocation_policy_version(),
                            tick_allocation_policy_hash: day_state
                                .tick_allocation_policy_hash()
                                .to_owned(),
                            tick_allocation_curve_hash: day_state
                                .tick_allocation_curve_hash()
                                .to_owned(),
                            participant_open_input_id: snapshot
                                .participant_open_input_id()
                                .to_owned(),
                            participant_open_input_hash: snapshot
                                .participant_open_input_hash()
                                .to_owned(),
                            participant_liquidity_input_id: snapshot
                                .participant_liquidity_input_id()
                                .to_owned(),
                            participant_liquidity_input_hash: snapshot
                                .participant_liquidity_input_hash()
                                .to_owned(),
                            market_base_snapshot_hash: snapshot
                                .market_base_snapshot_hash()
                                .to_owned(),
                            instrument_status: lane.instrument_status(),
                            instrument_availability: lane.availability(),
                            participant_context: None,
                        };
                        lanes.insert(
                            instrument_id.clone(),
                            MarketDayOpenLaneFactsV1::new(input).map_err(|error| {
                                LiveFailure::diagnostic("SXB-LIVE-TEST", error.to_string())
                            })?,
                        );
                    }
                    let facts = MarketDayOpenFactsV1::new(
                        next_day,
                        clock.generation_id().to_string(),
                        ticks_per_day,
                        lanes,
                    )
                    .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-TEST", error.to_string()))?;
                    let mut facts_map = std::collections::BTreeMap::new();
                    facts_map.insert(next_day, facts);
                    (
                        MarketClockTargetV1::new(next_day, 0).map_err(|error| {
                            LiveFailure::diagnostic("SXB-LIVE-TEST", error.to_string())
                        })?,
                        facts_map,
                    )
                };
                let outcome = advance_live_market_session(
                    entry.committed.runtime.clone(),
                    (*entry.committed.market).clone(),
                    LiveMarketSideDomainStateV1 {
                        fund_runtime: None,
                        dividend_runtime: None,
                        company_day: None,
                    },
                    LiveMarketAdvancePlanV1 {
                        request_id: format!("abi-expiry-setup-{index}"),
                        request_hash: "a".repeat(64),
                        target,
                        day_open_facts,
                        company_day_observations: Vec::new(),
                    },
                )
                .map_err(|error: LiveRuntimeError| {
                    LiveFailure::diagnostic("SXB-LIVE-TEST", error.to_string())
                })?;
                entry.committed.runtime = outcome.runtime;
                entry.committed.market = std::sync::Arc::new(outcome.market);
                let snapshot = entry
                    .committed
                    .runtime
                    .capture_snapshot()
                    .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-TEST", error.to_string()))?;
                entry.state_hash = entry
                    .committed
                    .state_hash_for_runtime_hash(snapshot.state_hash())
                    .map_err(|failure| failure)?;
                index = index.checked_add(1).ok_or_else(|| {
                    LiveFailure::diagnostic("SXB-LIVE-TEST", "setup index overflow")
                })?;
            }
            Ok(())
        })
        .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic).into())
    }

    #[test]
    fn expiry_maps_all_account_settlements_and_does_not_leak_internal_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let fixture = setup()?;
        let first = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
            &open_request(&fixture, 2, "abi-expiry-a", "LONG").to_string(),
        )?;
        let expected_contract_id = contract_id(&first)?.to_owned();
        let mut second_request = open_request(&fixture, 3, "abi-expiry-b", "LONG");
        second_request["accountId"] = json!("acct-beta");
        let second = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
            &second_request.to_string(),
        )?;
        assert_eq!(contract_id(&second)?, expected_contract_id);

        advance_runtime_to_expiry(fixture.handle_id)?;
        let current = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": fixture.generation,
                "expectedSequence": 4,
                "expectedDayId": 30,
                "expectedTick": 0,
                "expectedCatalogStateHash": fixture.catalog_state_hash,
                "expectedQuoteStateHash": fixture.quote_state_hash,
            })
            .to_string(),
        )?;
        assert_eq!(current["status"], "COMMODITY_BOOK");
        assert_eq!(current["result"]["positionCount"], 2);
        assert_no_internal_hash_fields(&current["result"]);
        let observed = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES,
            &json!({
                "expectedGeneration": fixture.generation,
                "expectedSequence": 4,
                "catalogStateHash": fixture.catalog_state_hash,
                "observations": [{
                    "marketId": "market-a",
                    "key": {"sourceModId": "vanilla", "commodityId": "ore"},
                    "gameDay": 30,
                    "tick": 0,
                    "supplyPriceRaw": 14000,
                    "demandPriceRaw": 12000,
                    "supplyUnits": 20,
                    "demandUnits": 20
                }]
            })
            .to_string(),
        )?;
        let final_quote_hash = observed["result"]["quoteStateHash"]
            .as_str()
            .ok_or("final quote hash is missing")?
            .to_owned();
        let settled = dispatch(
            fixture.handle_id,
            LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY,
            &json!({
                "schemaVersion": 1,
                "expectedGeneration": fixture.generation,
                "expectedSequence": 5,
                "expectedDayId": 30,
                "expectedTick": 0,
                "expectedCatalogStateHash": fixture.catalog_state_hash,
                "expectedQuoteStateHash": final_quote_hash,
                "requestId": "abi-expiry-settle",
                "contractInstrumentId": expected_contract_id,
            })
            .to_string(),
        )?;
        assert_eq!(
            settled["status"], "COMMODITY_EXPIRY_SETTLED",
            "expiry response: {settled}"
        );
        assert_eq!(
            settled["result"]["settlements"].as_array().map(Vec::len),
            Some(2)
        );
        assert!(settled["result"].get("commandHash").is_none());
        assert!(settled["result"]["settlements"][0]
            .get("settlementId")
            .is_none());
        assert_no_internal_hash_fields(&settled["result"]);
        close_handle(fixture.handle_id)?;
        Ok(())
    }

    #[test]
    fn legacy_snapshot_requires_market_clock_migration() -> Result<(), Box<dyn std::error::Error>> {
        let rejected = dispatch(
            0,
            LIVE_BUFFER_OPERATION_RESTORE,
            LEGACY_V8_SNAPSHOT.trim_end_matches(['\r', '\n']),
        )?;
        assert_eq!(rejected["status"], "ERROR");
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-MIGRATION-REQUIRED");
        assert!(rejected["handleId"].is_null());
        Ok(())
    }
}
