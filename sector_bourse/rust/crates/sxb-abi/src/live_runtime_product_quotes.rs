//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_product_quotes.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   在已安装产品目录的 live handle 上安装、读取和原子更新商品公开报价快照，
//!   把逐市场游戏观测交给 Rust 产品域聚合，并通过 handle 的统一 committed state 发布。
//!
//! 边界与不变量：
//!   所有写操作必须匹配 generation 和 sequence；观测还必须匹配当前 catalog state hash。
//!   报价状态只接受产品目录中已注册的商品，时间回归、未知市场身份、重复键和不规范快照均
//!   失败关闭。读取操作不推进 sequence，写入失败不改变运行时、目录、报价或 sequence。
//!
//! 失败语义：
//!   解码、策略栅栏、容量、序列化或发布任一步失败都返回结构化 LiveFailure，handle 保留
//!   调用前状态；同快照重试只在丢失响应窗口内返回 UNCHANGED。
//!
//! 已知风险：
//!   公开价格是引擎参考价，不证明成交量或无限深度；当前快照仍需接入 HISTORY owner 才能
//!   在正式 Campaign Save/load 中往返。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use super::attach_observation;
#[cfg(test)]
use super::{commit_committed_candidate, guarded, parse_request, LiveHandleResponse};
use super::{
    commit_committed_candidate_typed, fence, fence_generation, run_handle, HandleEntry,
    LiveFailure, Observation, SharedProductQuoteSnapshot, MAX_ACTIVE_PRODUCT_QUOTE_BYTES,
};
use crate::live_protocol_result_models::{
    CommodityKeyViewModel, CommodityQuoteViewModel, ProductIndexLevelViewModel,
    ProductIndexLevelsResultModel, ProductQuoteMutationResultModel, ProductQuoteReadResultModel,
    QuoteDailyBarViewModel, QuoteHistorySeriesModel,
};
use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use sxb_products::{
    decode_commodity_quotes_binary, encode_commodity_quotes_binary, CommodityKeyV1,
    CommodityMarketQuoteV1, CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1, CommodityQuoteV1,
    IndexComponentPriceV1,
};
use sxb_types::{Price, Quantity};

const MAX_PRODUCT_QUOTE_SNAPSHOT_BYTES: usize = 64 * 1024 * 1024;

static PRODUCT_QUOTE_SNAPSHOTS: OnceLock<
    Mutex<std::collections::BTreeMap<String, Weak<SharedProductQuoteSnapshot>>>,
> = OnceLock::new();

/// 安装一个从 HISTORY 恢复的 canonical 商品报价快照。
#[cfg(test)]
pub(crate) fn install_product_quotes(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductQuoteInstallRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let catalog = require_catalog(entry, &before)?;
            if catalog.snapshot.state_hash() != request.catalog_state_hash {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-PRODUCT-QUOTE-CATALOG",
                    before,
                ));
            }
            if request.quote_snapshot.len() > MAX_PRODUCT_QUOTE_SNAPSHOT_BYTES {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before)
                        .diagnostic_with("quote snapshot exceeds 64 MiB bytes"),
                );
            }
            let snapshot =
                decode_commodity_quotes_binary(&request.quote_snapshot).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            require_catalog_members(catalog.snapshot.catalog(), snapshot.registry(), &before)?;
            publish_product_quotes(
                handle_id,
                entry,
                before,
                snapshot,
                request.expected_sequence,
                "PRODUCT_QUOTES_INSTALLED",
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 读取当前 canonical 商品报价快照，供 Save 绑定 HISTORY owner。
#[cfg(test)]
pub(crate) fn read_product_quote_snapshot(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductQuoteSnapshotReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let Some(quotes) = entry.committed.product_quotes.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_PRODUCT_QUOTES",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let quote_snapshot =
                encode_commodity_quotes_binary(&quotes.snapshot).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(LiveHandleResponse::success(
                "PRODUCT_QUOTE_SNAPSHOT",
                handle_id,
                before,
                Some(json!({
                    "quoteSnapshot": quote_snapshot,
                    "quoteStateHash": quotes.snapshot.registry().state_hash(),
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn read_product_quote_snapshot_live_typed(
    handle_id: u64,
    request: FencedProductQuoteSnapshotReadRequest,
) -> Result<(Observation, &'static str, ProductQuoteSnapshotReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let Some(quotes) = entry.committed.product_quotes.as_ref() else {
            return Ok((
                before,
                "NO_PRODUCT_QUOTES",
                ProductQuoteSnapshotReadResult {
                    quote_snapshot: Vec::new(),
                    quote_state_hash: String::new(),
                },
            ));
        };
        let quote_snapshot = encode_commodity_quotes_binary(&quotes.snapshot).map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                .diagnostic_with(error.to_string())
        })?;
        Ok((
            before,
            "PRODUCT_QUOTE_SNAPSHOT",
            ProductQuoteSnapshotReadResult {
                quote_snapshot,
                quote_state_hash: quotes.snapshot.registry().state_hash().to_owned(),
            },
        ))
    })
}

/// 原子观测一批主线程读取的逐市场公开供需报价。
#[cfg(test)]
pub(crate) fn observe_product_quotes(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductQuoteObservationRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let catalog = require_catalog(entry, &before)?;
            if catalog.snapshot.state_hash() != request.catalog_state_hash {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-PRODUCT-QUOTE-CATALOG",
                    before,
                ));
            }
            let observations = request
                .observations
                .iter()
                .map(ProductMarketQuoteDto::to_domain)
                .collect::<Result<Vec<_>, _>>()
                .map_err(|failure| attach_observation(failure, &before))?;
            require_sorted_unique_market_quotes(&observations, &before)?;
            let mut registry = entry
                .committed
                .product_quotes
                .as_ref()
                .map(|value| value.snapshot.registry().clone())
                .unwrap_or(CommodityQuoteRegistryV1::empty().map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                        .diagnostic_with(error.to_string())
                })?);
            let result = registry
                .observe(catalog.snapshot.catalog(), &observations)
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            let snapshot = CommodityQuoteSnapshotV1::new(registry);
            let result_json = json!({
                "changedCount": result.changed_count(),
                "matchedCount": result.matched_count(),
                "quotes": result.quotes().iter().map(quote_json).collect::<Vec<_>>(),
            });
            publish_product_quotes_with_result(
                handle_id,
                entry,
                before,
                snapshot,
                request.expected_sequence,
                "PRODUCT_QUOTES_UPDATED",
                result.changed_count(),
                result_json,
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 读取最新报价列表，并可为一个商品返回有界日线尾部。
#[cfg(test)]
pub(crate) fn read_product_quotes(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductQuoteReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let Some(snapshot) = entry.committed.product_quotes.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_PRODUCT_QUOTES",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let key = request
                .key
                .as_ref()
                .map(CommodityKeyDto::to_domain)
                .transpose()
                .map_err(|failure| attach_observation(failure, &before))?;
            let selected = selected_quotes(snapshot.snapshot.registry(), key.as_ref(), &before)?;
            let history = match key.as_ref() {
                Some(key) if request.history_days > 0 => snapshot
                    .snapshot
                    .registry()
                    .history(key)
                    .map(|bars| {
                        let start = bars.len().saturating_sub(request.history_days as usize);
                        bars[start..].iter().map(bar_json).collect::<Vec<_>>()
                    })
                    .unwrap_or_default(),
                _ => Vec::new(),
            };
            Ok(LiveHandleResponse::success(
                "PRODUCT_QUOTES",
                handle_id,
                before,
                Some(json!({
                    "quoteStateHash": snapshot.snapshot.registry().state_hash(),
                    "quotes": selected.iter().map(|value| quote_json(value)).collect::<Vec<_>>(),
                    "history": history,
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 使用当前已提交股票报价计算产品目录中的全部指数水平。
#[cfg(test)]
pub(crate) fn read_product_index_levels(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductIndexLevelReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let catalog = require_catalog(entry, &before)?;
            let market = entry.committed.market.view();
            let game_day = market.day_id();
            let mut values = Vec::with_capacity(catalog.snapshot.catalog().indices().len());
            for definition in catalog.snapshot.catalog().indices().values() {
                let mut prices = Vec::with_capacity(definition.components().len());
                let mut missing = Vec::new();
                for component in definition.components() {
                    match market.quote(component.instrument_id()) {
                        Some(quote) => prices.push(
                            IndexComponentPriceV1::new(
                                component.instrument_id().to_owned(),
                                quote.clean_mark(),
                            )
                            .map_err(|error| {
                                LiveFailure::with_observation(
                                    "SXB-LIVE-PRODUCT-INDEX",
                                    before.clone(),
                                )
                                .diagnostic_with(error.to_string())
                            })?,
                        ),
                        None => missing.push(component.instrument_id()),
                    }
                }
                if missing.is_empty() {
                    let level = definition.calculate_level(&prices).map_err(|error| {
                        LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before.clone())
                            .diagnostic_with(error.to_string())
                    })?;
                    values.push(json!({
                        "indexId": definition.index_id(),
                        "kind": definition.kind().persisted_name(),
                        "definitionHash": definition.definition_hash(),
                        "status": "AVAILABLE",
                        "levelRaw": level.raw(),
                        "missingComponentIds": [],
                    }));
                } else {
                    values.push(json!({
                        "indexId": definition.index_id(),
                        "kind": definition.kind().persisted_name(),
                        "definitionHash": definition.definition_hash(),
                        "status": "UNAVAILABLE",
                        "levelRaw": null,
                        "missingComponentIds": missing,
                    }));
                }
            }
            Ok(LiveHandleResponse::success(
                "PRODUCT_INDEX_LEVELS",
                handle_id,
                before,
                Some(json!({
                    "catalogStateHash": catalog.snapshot.state_hash(),
                    "gameDay": game_day,
                    "indices": values,
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[allow(clippy::too_many_arguments)]
fn publish_product_quotes_typed(
    entry: &mut HandleEntry,
    before: Observation,
    snapshot: CommodityQuoteSnapshotV1,
    expected_sequence: u64,
    applied_status: &'static str,
    changed_count: u64,
    matched_count: u64,
    quotes: Vec<CommodityQuoteViewModel>,
) -> Result<(Observation, &'static str, ProductQuoteMutationResultModel), LiveFailure> {
    let quote_snapshot = encode_commodity_quotes_binary(&snapshot).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    let quote_state_hash = snapshot.registry().state_hash().to_owned();
    let same_snapshot = entry
        .committed
        .product_quotes
        .as_ref()
        .is_some_and(|existing| existing.snapshot == snapshot);
    if changed_count == 0 || same_snapshot {
        let retry_after_lost_response = expected_sequence != entry.sequence
            && expected_sequence.checked_add(1) == Some(entry.sequence);
        if expected_sequence != entry.sequence && !retry_after_lost_response {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
        return Ok((
            before,
            "UNCHANGED",
            ProductQuoteMutationResultModel {
                changed_count: 0,
                matched_count,
                quotes,
                quote_state_hash,
                changed: false,
            },
        ));
    }
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    let shared = share_product_quotes(
        snapshot,
        quote_snapshot.len(),
        entry.committed.product_quotes.as_ref(),
    )
    .map_err(|failure| attach_observation(failure, &before))?;
    let mut candidate = entry.committed.clone();
    candidate.product_quotes = Some(shared);
    commit_committed_candidate_typed(
        entry,
        candidate,
        before,
        applied_status,
        ProductQuoteMutationResultModel {
            changed_count,
            matched_count,
            quotes,
            quote_state_hash,
            changed: true,
        },
    )
}

fn op_034_observe_product_quotes_live_typed(
    handle_id: u64,
    request: FencedProductQuoteObservationRequest,
) -> Result<(Observation, &'static str, ProductQuoteMutationResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        let catalog = require_catalog(entry, &before)?;
        if catalog.snapshot.state_hash() != request.catalog_state_hash {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-PRODUCT-QUOTE-CATALOG",
                before,
            ));
        }
        let observations = request
            .observations
            .iter()
            .map(ProductMarketQuoteDto::to_domain)
            .collect::<Result<Vec<_>, _>>()
            .map_err(|failure| attach_observation(failure, &before))?
            .into_iter()
            .filter(|observation| {
                catalog
                    .snapshot
                    .catalog()
                    .registry()
                    .record(observation.commodity())
                    .is_some()
            })
            .collect::<Vec<_>>();
        require_sorted_unique_market_quotes(&observations, &before)?;
        let mut registry = entry
            .committed
            .product_quotes
            .as_ref()
            .map(|value| value.snapshot.registry().clone())
            .unwrap_or(CommodityQuoteRegistryV1::empty().map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                    .diagnostic_with(error.to_string())
            })?);
        let result = registry
            .observe(catalog.snapshot.catalog(), &observations)
            .map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
        let snapshot = CommodityQuoteSnapshotV1::new(registry);
        publish_product_quotes_typed(
            entry,
            before,
            snapshot,
            request.expected_sequence,
            "PRODUCT_QUOTES_UPDATED",
            u64::from(result.changed_count()),
            u64::from(result.matched_count()),
            result
                .quotes()
                .iter()
                .map(commodity_key_quote_model)
                .collect(),
        )
    })
}

fn op_035_read_product_quotes_live_typed(
    handle_id: u64,
    request: FencedProductQuoteReadRequest,
) -> Result<(Observation, &'static str, ProductQuoteReadResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let Some(snapshot) = entry.committed.product_quotes.as_ref() else {
            return Ok((
                before,
                "NO_PRODUCT_QUOTES",
                ProductQuoteReadResultModel {
                    quote_state_hash: String::new(),
                    quotes: Vec::new(),
                    history: Vec::new(),
                },
            ));
        };
        let key = request
            .key
            .as_ref()
            .map(CommodityKeyDto::to_domain)
            .transpose()
            .map_err(|failure| attach_observation(failure, &before))?;
        let selected = selected_quotes(snapshot.snapshot.registry(), key.as_ref(), &before)?;
        let history = match key.as_ref() {
            Some(key) if request.history_days > 0 => snapshot
                .snapshot
                .registry()
                .history(key)
                .map(|bars| {
                    let requested = usize::try_from(request.history_days).unwrap_or(usize::MAX);
                    let start = bars.len().saturating_sub(requested);
                    vec![QuoteHistorySeriesModel {
                        instrument_id: format!("{}:{}", key.source_mod_id(), key.commodity_id()),
                        bars: bars[start..].iter().map(commodity_bar_model).collect(),
                    }]
                })
                .unwrap_or_default(),
            _ => Vec::new(),
        };
        Ok((
            before,
            "PRODUCT_QUOTES",
            ProductQuoteReadResultModel {
                quote_state_hash: snapshot.snapshot.registry().state_hash().to_owned(),
                quotes: selected
                    .iter()
                    .map(|value| commodity_key_quote_model(value))
                    .collect(),
                history,
            },
        ))
    })
}

fn op_036_install_product_quotes_live_typed(
    handle_id: u64,
    request: FencedProductQuoteInstallRequest,
) -> Result<(Observation, &'static str, ProductQuoteMutationResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence_generation(entry, &request.expected_generation, &before)?;
        let catalog = require_catalog(entry, &before)?;
        if catalog.snapshot.state_hash() != request.catalog_state_hash {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-PRODUCT-QUOTE-CATALOG",
                before,
            ));
        }
        if request.quote_snapshot.len() > MAX_PRODUCT_QUOTE_SNAPSHOT_BYTES {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before)
                    .diagnostic_with("quote snapshot exceeds 64 MiB bytes"),
            );
        }
        let snapshot =
            decode_commodity_quotes_binary(&request.quote_snapshot).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
        require_catalog_members(catalog.snapshot.catalog(), snapshot.registry(), &before)?;
        publish_product_quotes_typed(
            entry,
            before,
            snapshot,
            request.expected_sequence,
            "PRODUCT_QUOTES_INSTALLED",
            1,
            0,
            Vec::new(),
        )
    })
}

fn op_038_read_product_index_levels_live_typed(
    handle_id: u64,
    request: FencedProductIndexLevelReadRequest,
) -> Result<(Observation, &'static str, ProductIndexLevelsResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let catalog = require_catalog(entry, &before)?;
        let market = entry.committed.market.view();
        let game_day = market.day_id();
        let mut indices = Vec::with_capacity(catalog.snapshot.catalog().indices().len());
        for definition in catalog.snapshot.catalog().indices().values() {
            let mut prices = Vec::with_capacity(definition.components().len());
            let mut missing = Vec::new();
            for component in definition.components() {
                match market.quote(component.instrument_id()) {
                    Some(quote) => prices.push(
                        IndexComponentPriceV1::new(
                            component.instrument_id().to_owned(),
                            quote.clean_mark(),
                        )
                        .map_err(|error| {
                            LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before.clone())
                                .diagnostic_with(error.to_string())
                        })?,
                    ),
                    None => missing.push(component.instrument_id().to_owned()),
                }
            }
            if missing.is_empty() {
                let level = definition.calculate_level(&prices).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-INDEX", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
                indices.push(ProductIndexLevelViewModel {
                    index_id: definition.index_id().to_owned(),
                    kind: definition.kind().persisted_name().to_owned(),
                    definition_hash: definition.definition_hash().to_owned(),
                    status: "AVAILABLE".to_owned(),
                    level_raw: Some(level.raw()),
                    missing_component_ids: Vec::new(),
                });
            } else {
                indices.push(ProductIndexLevelViewModel {
                    index_id: definition.index_id().to_owned(),
                    kind: definition.kind().persisted_name().to_owned(),
                    definition_hash: definition.definition_hash().to_owned(),
                    status: "UNAVAILABLE".to_owned(),
                    level_raw: None,
                    missing_component_ids: missing,
                });
            }
        }
        Ok((
            before,
            "PRODUCT_INDEX_LEVELS",
            ProductIndexLevelsResultModel {
                catalog_state_hash: catalog.snapshot.state_hash().to_owned(),
                game_day,
                indices,
            },
        ))
    })
}

#[cfg(test)]
fn publish_product_quotes(
    handle_id: u64,
    entry: &mut HandleEntry,
    before: Observation,
    snapshot: CommodityQuoteSnapshotV1,
    expected_sequence: u64,
    applied_status: &'static str,
) -> Result<LiveHandleResponse, LiveFailure> {
    publish_product_quotes_with_result(
        handle_id,
        entry,
        before,
        snapshot,
        expected_sequence,
        applied_status,
        1,
        json!({
            "changedCount": 1,
            "matchedCount": 0,
            "quotes": [],
        }),
    )
}

#[allow(clippy::too_many_arguments)]
#[cfg(test)]
fn publish_product_quotes_with_result(
    handle_id: u64,
    entry: &mut HandleEntry,
    before: Observation,
    snapshot: CommodityQuoteSnapshotV1,
    expected_sequence: u64,
    applied_status: &'static str,
    changed_count: u32,
    mut result: Value,
) -> Result<LiveHandleResponse, LiveFailure> {
    let quote_snapshot = encode_commodity_quotes_binary(&snapshot).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    let same_snapshot = entry
        .committed
        .product_quotes
        .as_ref()
        .is_some_and(|existing| existing.snapshot == snapshot);
    if changed_count == 0 || same_snapshot {
        let retry_after_lost_response = expected_sequence != entry.sequence
            && expected_sequence.checked_add(1) == Some(entry.sequence);
        if expected_sequence != entry.sequence && !retry_after_lost_response {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
        if let Some(object) = result.as_object_mut() {
            object.insert("changedCount".to_owned(), json!(0));
        }
        add_product_quote_result_fields(&mut result, &snapshot, &quote_snapshot, false)?;
        return Ok(LiveHandleResponse::success(
            "UNCHANGED",
            handle_id,
            before,
            Some(result),
            None,
        ));
    }
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    let shared = share_product_quotes(
        snapshot,
        quote_snapshot.len(),
        entry.committed.product_quotes.as_ref(),
    )
    .map_err(|failure| attach_observation(failure, &before))?;
    let mut candidate = entry.committed.clone();
    candidate.product_quotes = Some(shared);
    add_product_quote_result_fields(
        &mut result,
        &candidate
            .product_quotes
            .as_ref()
            .ok_or_else(|| LiveFailure::new("SXB-LIVE-PRODUCT-QUOTE"))?
            .snapshot,
        &quote_snapshot,
        true,
    )?;
    commit_committed_candidate(
        handle_id,
        entry,
        candidate,
        before,
        applied_status,
        result,
        None,
    )
}

#[cfg(test)]
fn add_product_quote_result_fields(
    result: &mut Value,
    snapshot: &CommodityQuoteSnapshotV1,
    quote_snapshot: &[u8],
    changed: bool,
) -> Result<(), LiveFailure> {
    let object = result.as_object_mut().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-LIVE-PRODUCT-QUOTE",
            "product quote result must be an object",
        )
    })?;
    object.insert("quoteSnapshot".to_owned(), json!(quote_snapshot));
    object.insert(
        "quoteStateHash".to_owned(),
        Value::String(snapshot.registry().state_hash().to_owned()),
    );
    object.insert("changed".to_owned(), Value::Bool(changed));
    Ok(())
}

fn require_catalog<'a>(
    entry: &'a HandleEntry,
    before: &Observation,
) -> Result<&'a Arc<super::SharedProductCatalog>, LiveFailure> {
    entry.committed.product_catalog.as_ref().ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-PRODUCT-CATALOG", before.clone())
            .diagnostic_with("product catalog is unavailable")
    })
}

fn require_catalog_members(
    catalog: &sxb_products::ProductCatalogV1,
    quotes: &CommodityQuoteRegistryV1,
    before: &Observation,
) -> Result<(), LiveFailure> {
    for key in quotes.series().keys() {
        if catalog.registry().record(key).is_none() {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                    .diagnostic_with("quote snapshot references an unknown commodity"),
            );
        }
    }
    Ok(())
}

fn require_sorted_unique_market_quotes(
    observations: &[CommodityMarketQuoteV1],
    before: &Observation,
) -> Result<(), LiveFailure> {
    let mut seen = BTreeSet::<(String, String, String)>::new();
    let mut previous: Option<(&str, &str, &str)> = None;
    for observation in observations {
        let identity = (
            observation.commodity().source_mod_id().to_owned(),
            observation.commodity().commodity_id().to_owned(),
            observation.market_id().to_owned(),
        );
        if !seen.insert(identity.clone()) {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                    .diagnostic_with("market quote identity is duplicated"),
            );
        }
        let current = (
            observation.commodity().source_mod_id(),
            observation.commodity().commodity_id(),
            observation.market_id(),
        );
        if previous.is_some_and(|value| value >= current) {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                    .diagnostic_with("market quotes must be sorted by commodity and market"),
            );
        }
        previous = Some(current);
    }
    Ok(())
}

fn selected_quotes<'a>(
    registry: &'a CommodityQuoteRegistryV1,
    key: Option<&CommodityKeyV1>,
    before: &Observation,
) -> Result<Vec<&'a CommodityQuoteV1>, LiveFailure> {
    match key {
        Some(key) => registry.quote(key).map(|value| vec![value]).ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                .diagnostic_with("requested commodity quote is unavailable")
        }),
        None => Ok(registry
            .series()
            .values()
            .map(|value| value.latest())
            .collect()),
    }
}

pub(super) fn share_product_quotes(
    snapshot: CommodityQuoteSnapshotV1,
    canonical_bytes: usize,
    replaced: Option<&Arc<SharedProductQuoteSnapshot>>,
) -> Result<Arc<SharedProductQuoteSnapshot>, LiveFailure> {
    let state_hash = snapshot.registry().state_hash().to_owned();
    let mut snapshots = lock_product_quote_snapshots();
    snapshots.retain(|_, value| value.strong_count() > 0);
    if let Some(existing) = snapshots.get(&state_hash).and_then(Weak::upgrade) {
        if existing.snapshot == snapshot {
            return Ok(existing);
        }
        return Err(LiveFailure::new("SXB-LIVE-PRODUCT-QUOTE-HASH"));
    }
    let mut active_bytes = 0usize;
    for value in snapshots.values().filter_map(Weak::upgrade) {
        active_bytes = active_bytes
            .checked_add(value.canonical_bytes)
            .ok_or_else(|| LiveFailure::new("SXB-LIVE-PRODUCT-QUOTE-CAPACITY"))?;
    }
    let replaced_bytes = replaced
        .filter(|old| Arc::strong_count(old) == 1)
        .map_or(0, |old| old.canonical_bytes);
    let next_bytes = active_bytes
        .checked_sub(replaced_bytes)
        .and_then(|value| value.checked_add(canonical_bytes))
        .ok_or_else(|| LiveFailure::new("SXB-LIVE-PRODUCT-QUOTE-CAPACITY"))?;
    if next_bytes > MAX_ACTIVE_PRODUCT_QUOTE_BYTES {
        return Err(LiveFailure::new("SXB-LIVE-PRODUCT-QUOTE-CAPACITY"));
    }
    let shared = Arc::new(SharedProductQuoteSnapshot {
        snapshot,
        canonical_bytes,
    });
    snapshots.insert(state_hash, Arc::downgrade(&shared));
    Ok(shared)
}

fn lock_product_quote_snapshots(
) -> MutexGuard<'static, std::collections::BTreeMap<String, Weak<SharedProductQuoteSnapshot>>> {
    match product_quote_snapshots().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn product_quote_snapshots(
) -> &'static Mutex<std::collections::BTreeMap<String, Weak<SharedProductQuoteSnapshot>>> {
    PRODUCT_QUOTE_SNAPSHOTS.get_or_init(|| Mutex::new(std::collections::BTreeMap::new()))
}

#[cfg(test)]
fn quote_json(value: &CommodityQuoteV1) -> Value {
    serde_json::to_value(commodity_key_quote_model(value)).unwrap_or(Value::Null)
}

#[cfg(test)]
fn bar_json(value: &sxb_products::CommodityDailyBarV1) -> Value {
    serde_json::to_value(commodity_bar_model(value)).unwrap_or(Value::Null)
}

fn commodity_key_model(key: &CommodityKeyV1) -> CommodityKeyViewModel {
    CommodityKeyViewModel {
        source_mod_id: key.source_mod_id().to_owned(),
        commodity_id: key.commodity_id().to_owned(),
    }
}

fn commodity_key_quote_model(value: &CommodityQuoteV1) -> CommodityQuoteViewModel {
    CommodityQuoteViewModel {
        commodity_key: commodity_key_model(value.commodity()),
        game_day: value.game_day(),
        tick: value.tick(),
        bid_raw: value.bid().map(Price::raw),
        ask_raw: value.ask().map(Price::raw),
        mid_raw: value.mid().raw(),
        supply_units: value.supply_units().units(),
        demand_units: value.demand_units().units(),
        market_count: u64::from(value.market_count()),
        source_hash: value.source_hash().to_owned(),
    }
}

fn commodity_bar_model(value: &sxb_products::CommodityDailyBarV1) -> QuoteDailyBarViewModel {
    QuoteDailyBarViewModel {
        game_day: value.game_day(),
        open_raw: value.open().raw(),
        high_raw: value.high().raw(),
        low_raw: value.low().raw(),
        close_raw: value.close().raw(),
        first_tick: value.first_tick(),
        last_tick: value.last_tick(),
        observation_count: u64::from(value.observation_count()),
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductQuoteInstallRequest {
    expected_generation: String,
    expected_sequence: u64,
    catalog_state_hash: String,
    quote_snapshot: Vec<u8>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductQuoteSnapshotReadRequest {
    expected_generation: String,
    expected_sequence: u64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ProductQuoteSnapshotReadResult {
    pub(super) quote_snapshot: Vec<u8>,
    pub(super) quote_state_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductQuoteObservationRequest {
    expected_generation: String,
    expected_sequence: u64,
    catalog_state_hash: String,
    observations: Vec<ProductMarketQuoteDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductQuoteReadRequest {
    expected_generation: String,
    expected_sequence: u64,
    key: Option<CommodityKeyDto>,
    history_days: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductIndexLevelReadRequest {
    expected_generation: String,
    expected_sequence: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityKeyDto {
    source_mod_id: String,
    commodity_id: String,
}

impl CommodityKeyDto {
    fn to_domain(&self) -> Result<CommodityKeyV1, LiveFailure> {
        CommodityKeyV1::new(self.source_mod_id.clone(), self.commodity_id.clone())
            .map_err(product_quote_failure)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductMarketQuoteDto {
    market_id: String,
    key: CommodityKeyDto,
    game_day: u64,
    tick: u64,
    supply_price_raw: Option<i64>,
    demand_price_raw: Option<i64>,
    supply_units: i64,
    demand_units: i64,
}

impl ProductMarketQuoteDto {
    fn to_domain(&self) -> Result<CommodityMarketQuoteV1, LiveFailure> {
        let supply_price = self
            .supply_price_raw
            .map(Price::from_raw)
            .transpose()
            .map_err(product_quote_failure)?;
        let demand_price = self
            .demand_price_raw
            .map(Price::from_raw)
            .transpose()
            .map_err(product_quote_failure)?;
        CommodityMarketQuoteV1::new(
            self.market_id.clone(),
            self.key.to_domain()?,
            self.game_day,
            self.tick,
            supply_price,
            demand_price,
            Quantity::from_units(self.supply_units).map_err(product_quote_failure)?,
            Quantity::from_units(self.demand_units).map_err(product_quote_failure)?,
        )
        .map_err(product_quote_failure)
    }
}

fn product_quote_failure(error: impl std::fmt::Display) -> LiveFailure {
    LiveFailure::diagnostic("SXB-LIVE-PRODUCT-QUOTE", error.to_string())
}

// @sxb-wire-bindings-begin live_runtime_product_quotes.rs
#[path = "wire_generated/live_runtime_product_quotes.rs"]
mod _sxb_wire_generated_live_runtime_product_quotes;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_product_quotes::*;
// @sxb-wire-bindings-end live_runtime_product_quotes.rs

#[cfg(test)]
mod tests {
    use super::{
        install_product_quotes, observe_product_quotes, read_product_quote_snapshot,
        read_product_quotes,
    };
    use serde_json::{json, Value};
    use sxb_products::{
        encode_product_catalog_binary, CommodityKeyV1, CommodityListingPolicyV1,
        CommodityObservationV1, CommodityRegistryV1, ExchangeVenuePolicyV1, ProductCatalogV1,
    };

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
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

    fn install_catalog(
        handle_id: u64,
        generation: &str,
        sequence: u64,
        catalog: &[u8],
    ) -> Result<Value, Box<dyn std::error::Error>> {
        response(&super::super::install_product_catalog(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": sequence,
                "catalogSnapshot": catalog,
            })
            .to_string(),
        ))
    }

    fn observation_request(generation: &str, sequence: u64, catalog_state_hash: &str) -> String {
        json!({
            "expectedGeneration": generation,
            "expectedSequence": sequence,
            "catalogStateHash": catalog_state_hash,
            "observations": [
                {
                    "marketId": "market-a",
                    "key": {
                        "sourceModId": "vanilla",
                        "commodityId": "ore"
                    },
                    "gameDay": 0,
                    "tick": 1,
                    "supplyPriceRaw": 12000,
                    "demandPriceRaw": 10000,
                    "supplyUnits": 5,
                    "demandUnits": 7
                }
            ]
        })
        .to_string()
    }

    #[test]
    fn quote_observation_is_fenced_replayable_and_returns_real_history(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        assert_eq!(initialized["status"], "INITIALIZED");
        let handle_id = handle(&initialized)?;
        let generation = initialized["generation"]
            .as_str()
            .ok_or("generation is missing")?;
        let catalog = catalog_snapshot()?;
        let installed = install_catalog(handle_id, generation, 0, &catalog)?;
        assert_eq!(installed["status"], "PRODUCT_CATALOG_INSTALLED");
        let catalog_state_hash = installed["result"]["catalogStateHash"]
            .as_str()
            .ok_or("catalog state hash is missing")?;

        let observed = response(&observe_product_quotes(
            handle_id,
            &observation_request(generation, 1, catalog_state_hash),
        ))?;
        assert_eq!(observed["status"], "PRODUCT_QUOTES_UPDATED");
        assert_eq!(observed["sequence"], 2);
        assert_eq!(observed["result"]["changedCount"], 1);
        assert_eq!(observed["result"]["matchedCount"], 1);
        assert_eq!(observed["result"]["quotes"][0]["midRaw"], 11000);

        let replay = response(&observe_product_quotes(
            handle_id,
            &observation_request(generation, 1, catalog_state_hash),
        ))?;
        assert_eq!(replay["status"], "UNCHANGED");
        assert_eq!(replay["sequence"], 2);
        assert_eq!(replay["result"]["changedCount"], 0);

        let history = response(&read_product_quotes(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 2,
                "key": {
                    "sourceModId": "vanilla",
                    "commodityId": "ore"
                },
                "historyDays": 10
            })
            .to_string(),
        ))?;
        assert_eq!(history["status"], "PRODUCT_QUOTES");
        assert_eq!(history["result"]["quotes"][0]["marketCount"], 1);
        assert_eq!(history["result"]["history"][0]["openRaw"], 11000);
        assert_eq!(history["result"]["history"][0]["closeRaw"], 11000);

        let snapshot = response(&read_product_quote_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 2
            })
            .to_string(),
        ))?;
        assert_eq!(snapshot["status"], "PRODUCT_QUOTE_SNAPSHOT");
        let quote_snapshot: Vec<u8> =
            serde_json::from_value(snapshot["result"]["quoteSnapshot"].clone())?;
        let installed_quotes = response(&install_product_quotes(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 2,
                "catalogStateHash": catalog_state_hash,
                "quoteSnapshot": quote_snapshot
            })
            .to_string(),
        ))?;
        assert_eq!(installed_quotes["status"], "UNCHANGED");
        assert_eq!(installed_quotes["sequence"], 2);

        let closed = response(&super::super::close(handle_id))?;
        assert_eq!(closed["status"], "CLOSED");
        Ok(())
    }
}
