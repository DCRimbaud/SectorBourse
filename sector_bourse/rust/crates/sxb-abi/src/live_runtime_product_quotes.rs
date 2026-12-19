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

use super::{
    attach_observation, commit_committed_candidate, fence, fence_generation, guarded,
    parse_request, run_handle, HandleEntry, LiveFailure, LiveHandleResponse, Observation,
    SharedProductQuoteSnapshot, MAX_ACTIVE_PRODUCT_QUOTE_BYTES,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use sxb_products::{
    decode_commodity_quotes, encode_commodity_quotes, CommodityKeyV1, CommodityMarketQuoteV1,
    CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1, CommodityQuoteV1, IndexComponentPriceV1,
};
use sxb_types::{Price, Quantity};

const MAX_PRODUCT_QUOTE_JSON_CHARACTERS: usize = 64 * 1024 * 1024;
const MAX_QUOTE_MARKETS_PER_REQUEST: usize = 65_536;
const MAX_QUOTE_READ_SERIES: usize = 4_096;
const MAX_QUOTE_HISTORY_DAYS_PER_READ: usize = 8_192;

static PRODUCT_QUOTE_SNAPSHOTS: OnceLock<
    Mutex<std::collections::BTreeMap<String, Weak<SharedProductQuoteSnapshot>>>,
> = OnceLock::new();

/// 安装一个从 HISTORY 恢复的 canonical 商品报价快照。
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
            if request.quote_json.len() > MAX_PRODUCT_QUOTE_JSON_CHARACTERS {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before)
                        .diagnostic_with("quote JSON exceeds 64 MiB characters"),
                );
            }
            let snapshot = decode_commodity_quotes(&request.quote_json).map_err(|error| {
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
            let quote_json = encode_commodity_quotes(&quotes.snapshot).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok(LiveHandleResponse::success(
                "PRODUCT_QUOTE_SNAPSHOT",
                handle_id,
                before,
                Some(json!({
                    "quoteJson": quote_json,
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

/// 原子观测一批主线程读取的逐市场公开供需报价。
pub(crate) fn observe_product_quotes(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedProductQuoteObservationRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            if request.observations.len() > MAX_QUOTE_MARKETS_PER_REQUEST {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before)
                        .diagnostic_with("market quote count exceeds 65536"),
                );
            }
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
            if request.history_days as usize > MAX_QUOTE_HISTORY_DAYS_PER_READ {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-PRODUCT-QUOTE", before)
                        .diagnostic_with("historyDays exceeds 8192"),
                );
            }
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
            let runtime = entry
                .committed
                .runtime
                .capture_snapshot()
                .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
            let game_day = runtime.day_id();
            let mut values = Vec::with_capacity(catalog.snapshot.catalog().indices().len());
            for definition in catalog.snapshot.catalog().indices().values() {
                let mut prices = Vec::with_capacity(definition.components().len());
                let mut missing = Vec::new();
                for component in definition.components() {
                    match runtime.quotes().get(component.instrument_id()) {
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
    let quote_json = encode_commodity_quotes(&snapshot).map_err(|error| {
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
        add_product_quote_result_fields(&mut result, &snapshot, &quote_json, false)?;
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
        quote_json.len(),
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
        &quote_json,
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

fn add_product_quote_result_fields(
    result: &mut Value,
    snapshot: &CommodityQuoteSnapshotV1,
    quote_json: &str,
    changed: bool,
) -> Result<(), LiveFailure> {
    let object = result.as_object_mut().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-LIVE-PRODUCT-QUOTE",
            "product quote result must be an object",
        )
    })?;
    object.insert("quoteJson".to_owned(), Value::String(quote_json.to_owned()));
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
        None => {
            if registry.series().len() > MAX_QUOTE_READ_SERIES {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-PRODUCT-QUOTE",
                    before.clone(),
                )
                .diagnostic_with("quote read series count exceeds 4096"));
            }
            Ok(registry
                .series()
                .values()
                .map(|value| value.latest())
                .collect())
        }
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

fn quote_json(value: &CommodityQuoteV1) -> Value {
    json!({
        "commodityKey": {
            "sourceModId": value.commodity().source_mod_id(),
            "commodityId": value.commodity().commodity_id(),
        },
        "gameDay": value.game_day(),
        "tick": value.tick(),
        "bidRaw": value.bid().map(Price::raw),
        "askRaw": value.ask().map(Price::raw),
        "midRaw": value.mid().raw(),
        "supplyUnits": value.supply_units().units(),
        "demandUnits": value.demand_units().units(),
        "marketCount": value.market_count(),
        "sourceHash": value.source_hash(),
    })
}

fn bar_json(value: &sxb_products::CommodityDailyBarV1) -> Value {
    json!({
        "gameDay": value.game_day(),
        "openRaw": value.open().raw(),
        "highRaw": value.high().raw(),
        "lowRaw": value.low().raw(),
        "closeRaw": value.close().raw(),
        "firstTick": value.first_tick(),
        "lastTick": value.last_tick(),
        "observationCount": value.observation_count(),
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductQuoteInstallRequest {
    expected_generation: String,
    expected_sequence: u64,
    catalog_state_hash: String,
    quote_json: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedProductQuoteSnapshotReadRequest {
    expected_generation: String,
    expected_sequence: u64,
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

#[cfg(test)]
mod tests {
    use super::{
        install_product_quotes, observe_product_quotes, read_product_quote_snapshot,
        read_product_quotes,
    };
    use serde_json::{json, Value};
    use sxb_products::{
        encode_product_catalog, CommodityKeyV1, CommodityListingPolicyV1, CommodityObservationV1,
        CommodityRegistryV1, ExchangeVenuePolicyV1, ProductCatalogV1,
    };

    const CONFIG: &str =
        include_str!("../../../fixtures/live-runtime/live-cash-stock-config-v1.json");

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn catalog_json() -> Result<String, Box<dyn std::error::Error>> {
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
        Ok(encode_product_catalog(&ProductCatalogV1::new(
            registry,
            Vec::new(),
        )?)?)
    }

    fn install_catalog(
        handle_id: u64,
        generation: &str,
        sequence: u64,
        catalog: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        response(&super::super::install_product_catalog(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": sequence,
                "catalogJson": catalog,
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
        let initialized = response(&super::super::initialize(CONFIG))?;
        assert_eq!(initialized["status"], "INITIALIZED");
        let handle_id = handle(&initialized)?;
        let generation = initialized["generation"]
            .as_str()
            .ok_or("generation is missing")?;
        let catalog = catalog_json()?;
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
        let quote_json = snapshot["result"]["quoteJson"]
            .as_str()
            .ok_or("quote JSON is missing")?;
        let installed_quotes = response(&install_product_quotes(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 2,
                "catalogStateHash": catalog_state_hash,
                "quoteJson": quote_json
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
