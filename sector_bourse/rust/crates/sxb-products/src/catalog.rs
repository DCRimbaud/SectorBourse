//! 商品注册表和指数定义的规范化产品目录快照。
//! 本模块只编解码值对象，不读取游戏市场、不生成报价、不修改账户，也不选择当前主力合约。
//! 解码必须重新构造每个子值并重算目录哈希；未知字段、非规范 JSON、重复身份和哈希漂移全部拒绝。
//!
//! 最近修改：2026-12-08 13:45:15 +08:00

use crate::catalog_observation::{apply_observations, CommodityCatalogObservationV1};
use crate::commodity::{
    CommodityKeyV1, CommodityListingPolicyV1, CommodityListingReasonV1, CommodityListingRecordV1,
    CommodityListingStateV1, CommodityRegistryV1,
};
use crate::contract::CommodityContractPolicyV1;
use crate::index::{IndexComponentV1, IndexDefinitionV1, IndexKindV1};
use crate::venue::ExchangeVenuePolicyV1;
use crate::{
    error, map_canonical, tagged_text, ProductErrorCode, ProductResult, PRODUCTS_SCHEMA_VERSION,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
};

const CATALOG_HASH_DOMAIN_V1: &str = "SXB_PRODUCT_CATALOG_V1";
const CATALOG_HASH_DOMAIN_V2: &str = "SXB_PRODUCT_CATALOG_V2";
const CATALOG_JSON_SCHEMA_VERSION: u32 = 2;

/// 产品目录快照允许的最大 canonical JSON 字节数。
pub const MAX_PRODUCT_CATALOG_BYTES: usize = 16 * 1024 * 1024;

/// 带商品注册表和指数定义的不可变产品目录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductCatalogV1 {
    registry: CommodityRegistryV1,
    indices: BTreeMap<String, IndexDefinitionV1>,
}

impl ProductCatalogV1 {
    /// 创建产品目录；指数身份必须唯一。
    pub fn new(
        registry: CommodityRegistryV1,
        indices: Vec<IndexDefinitionV1>,
    ) -> ProductResult<Self> {
        let mut by_id = BTreeMap::new();
        for index in indices {
            let index_id = index.index_id().to_owned();
            if by_id.insert(index_id, index).is_some() {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "product catalog contains duplicate index identity",
                ));
            }
        }
        Ok(Self {
            registry,
            indices: by_id,
        })
    }

    /// 创建空产品目录。
    pub fn empty(
        policy: CommodityListingPolicyV1,
        venue: ExchangeVenuePolicyV1,
    ) -> ProductResult<Self> {
        Self::new(CommodityRegistryV1::new(policy, venue), Vec::new())
    }

    /// 从零创建产品目录并应用一组实时经济观测。
    pub fn from_catalog_observations(
        policy: CommodityListingPolicyV1,
        venue: ExchangeVenuePolicyV1,
        observations: &[CommodityCatalogObservationV1],
    ) -> ProductResult<Self> {
        let mut registry = CommodityRegistryV1::new(policy, venue);
        apply_observations(&mut registry, observations)?;
        Self::new(registry, Vec::new())
    }

    /// 保留现有上市政策、法域和指数，并应用一组实时经济观测。
    pub fn with_catalog_observations(
        &self,
        observations: &[CommodityCatalogObservationV1],
    ) -> ProductResult<Self> {
        let mut registry = self.registry.clone();
        apply_observations(&mut registry, observations)?;
        Self::new(registry, self.indices.values().cloned().collect())
    }

    /// 把明确认证为来源消失的商品转为停牌，保留历史和指数定义。
    pub fn with_source_missing(
        &self,
        keys: &[CommodityKeyV1],
        as_of_game_day: u64,
    ) -> ProductResult<Self> {
        let mut registry = self.registry.clone();
        let mut seen = std::collections::BTreeSet::new();
        for key in keys {
            if !seen.insert(key.clone()) {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "source-missing key is duplicated",
                ));
            }
            registry.mark_source_missing(key, as_of_game_day)?;
        }
        Self::new(registry, self.indices.values().cloned().collect())
    }

    /// 返回商品注册表。
    #[must_use]
    pub const fn registry(&self) -> &CommodityRegistryV1 {
        &self.registry
    }

    /// 返回只读指数定义。
    #[must_use]
    pub const fn indices(&self) -> &BTreeMap<String, IndexDefinitionV1> {
        &self.indices
    }

    /// 按公司目录股票主键映射重建全部指数定义及其派生哈希。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> ProductResult<Self> {
        let indices = self
            .indices
            .values()
            .map(|index| index.rekey_company_catalog(instrument_ids))
            .collect::<ProductResult<Vec<_>>>()?;
        Self::new(self.registry.clone(), indices)
    }

    /// 为全部 `LISTED` 商品派生当前主力合约。
    ///
    /// 该视图不写入目录；序列身份由商品和周期确定性派生，已持有的旧合约不得被自动替换。
    pub fn current_commodity_contracts(
        &self,
        policy: &CommodityContractPolicyV1,
        game_day: u64,
    ) -> ProductResult<BTreeMap<CommodityKeyV1, crate::CommodityContractV1>> {
        let mut contracts = BTreeMap::new();
        for key in self.registry.listed_keys() {
            contracts.insert(key.clone(), policy.current_contract(key, game_day)?);
        }
        Ok(contracts)
    }
}

/// 带独立状态哈希的产品目录快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductCatalogSnapshotV1 {
    schema_version: u32,
    catalog: ProductCatalogV1,
    state_hash: String,
}

impl ProductCatalogSnapshotV1 {
    /// 从完整产品目录创建快照并派生状态哈希。
    pub fn new(catalog: ProductCatalogV1) -> ProductResult<Self> {
        let state_hash = compute_catalog_hash(&catalog, PRODUCTS_SCHEMA_VERSION, true)?;
        Ok(Self {
            schema_version: PRODUCTS_SCHEMA_VERSION,
            catalog,
            state_hash,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回产品目录。
    #[must_use]
    pub const fn catalog(&self) -> &ProductCatalogV1 {
        &self.catalog
    }

    /// 返回目录状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 按公司目录股票主键映射重建目录快照并重新派生状态哈希。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> ProductResult<Self> {
        Self::new(self.catalog.rekey_company_catalog(instrument_ids)?)
    }
}

/// 把一个产品目录编码为严格 canonical JSON。
pub fn encode_product_catalog(catalog: &ProductCatalogV1) -> ProductResult<String> {
    let document = catalog_json(
        catalog,
        PRODUCTS_SCHEMA_VERSION,
        CATALOG_JSON_SCHEMA_VERSION,
        true,
    )?;
    let source = serde_json::to_string(&document)
        .map_err(|failure| error(ProductErrorCode::HashEncoding, failure.to_string()))?;
    if source.len() > MAX_PRODUCT_CATALOG_BYTES {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "product catalog exceeds the canonical size limit",
        ));
    }
    Ok(source)
}

fn encode_legacy_product_catalog(catalog: &ProductCatalogV1) -> ProductResult<String> {
    let document = catalog_json(catalog, 1, 1, false)?;
    let source = serde_json::to_string(&document)
        .map_err(|failure| error(ProductErrorCode::HashEncoding, failure.to_string()))?;
    if source.len() > MAX_PRODUCT_CATALOG_BYTES {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "legacy product catalog exceeds the canonical size limit",
        ));
    }
    Ok(source)
}

/// 从严格 canonical JSON 解码产品目录快照。
pub fn decode_product_catalog(source: &str) -> ProductResult<ProductCatalogSnapshotV1> {
    if source.len() > MAX_PRODUCT_CATALOG_BYTES {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "product catalog exceeds the canonical size limit",
        ));
    }
    let value: serde_json::Value = serde_json::from_str(source)
        .map_err(|failure| error(ProductErrorCode::InvalidState, failure.to_string()))?;
    let document: CatalogJson = serde_json::from_value(value)
        .map_err(|failure| error(ProductErrorCode::InvalidState, failure.to_string()))?;
    let is_current = document.schema_version == PRODUCTS_SCHEMA_VERSION
        && document.json_schema_version == CATALOG_JSON_SCHEMA_VERSION;
    let is_legacy = document.schema_version == 1 && document.json_schema_version == 1;
    if !is_current && !is_legacy {
        return Err(error(
            ProductErrorCode::InvalidState,
            "product catalog schema version mismatch",
        ));
    }
    let catalog = rebuild_catalog(document, is_current)?;
    let canonical = if is_current {
        encode_product_catalog(&catalog)?
    } else {
        encode_legacy_product_catalog(&catalog)?
    };
    if canonical != source {
        return Err(error(
            ProductErrorCode::InvalidState,
            "product catalog source is not canonical JSON",
        ));
    }
    ProductCatalogSnapshotV1::new(catalog)
}

/// 把当前产品目录编码为版本化二进制快照。
pub fn encode_product_catalog_binary(catalog: &ProductCatalogV1) -> ProductResult<Vec<u8>> {
    let document = catalog_json(
        catalog,
        PRODUCTS_SCHEMA_VERSION,
        CATALOG_JSON_SCHEMA_VERSION,
        true,
    )?;
    let document = CatalogBinaryJson::from(document);
    encode_binary_snapshot(
        BinarySnapshotKind::ProductCatalog,
        &document,
        MAX_PRODUCT_CATALOG_BYTES,
    )
    .map_err(|failure| {
        error(
            ProductErrorCode::HashEncoding,
            format!("product catalog binary encoding failed: {failure}"),
        )
    })
}

/// 严格解码版本化二进制产品目录快照并重算目录状态哈希。
pub fn decode_product_catalog_binary(source: &[u8]) -> ProductResult<ProductCatalogSnapshotV1> {
    let document: CatalogBinaryJson = decode_binary_snapshot(
        BinarySnapshotKind::ProductCatalog,
        source,
        MAX_PRODUCT_CATALOG_BYTES,
    )
    .map_err(|failure| {
        error(
            ProductErrorCode::InvalidState,
            format!("product catalog binary decoding failed: {failure}"),
        )
    })?;
    let document = document.into_json();
    if document.schema_version != PRODUCTS_SCHEMA_VERSION
        || document.json_schema_version != CATALOG_JSON_SCHEMA_VERSION
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "product catalog binary schema version mismatch",
        ));
    }
    let expected_hash = document.state_hash.clone();
    let catalog = rebuild_catalog(document, true)?;
    let snapshot = ProductCatalogSnapshotV1::new(catalog)?;
    if snapshot.state_hash() != expected_hash {
        return Err(error(
            ProductErrorCode::InvalidState,
            "product catalog binary state hash mismatch",
        ));
    }
    Ok(snapshot)
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CatalogJson {
    schema_version: u32,
    json_schema_version: u32,
    policy: PolicyJson,
    venue: VenueJson,
    commodities: Vec<CommodityRecordJson>,
    indices: Vec<IndexJson>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
struct CatalogBinaryJson {
    schema_version: u32,
    json_schema_version: u32,
    policy: PolicyJson,
    venue: VenueJson,
    commodities: Vec<CommodityRecordBinaryJson>,
    indices: Vec<IndexJson>,
    state_hash: String,
}

impl From<CatalogJson> for CatalogBinaryJson {
    fn from(value: CatalogJson) -> Self {
        Self {
            schema_version: value.schema_version,
            json_schema_version: value.json_schema_version,
            policy: value.policy,
            venue: value.venue,
            commodities: value.commodities.into_iter().map(Into::into).collect(),
            indices: value.indices,
            state_hash: value.state_hash,
        }
    }
}

impl CatalogBinaryJson {
    fn into_json(self) -> CatalogJson {
        CatalogJson {
            schema_version: self.schema_version,
            json_schema_version: self.json_schema_version,
            policy: self.policy,
            venue: self.venue,
            commodities: self.commodities.into_iter().map(Into::into).collect(),
            indices: self.indices,
            state_hash: self.state_hash,
        }
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyJson {
    policy_id: String,
    minimum_history_game_days: u32,
    minimum_active_trade_days: u32,
    minimum_production_markets: u32,
    minimum_demand_markets: u32,
    minimum_economic_scale: u64,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct VenueJson {
    venue_id: String,
    jurisdiction_id: String,
    prohibited_commodities: Vec<CommodityKeyJson>,
    policy_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityKeyJson {
    source_mod_id: String,
    commodity_id: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityRecordJson {
    schema_version: u32,
    key: CommodityKeyJson,
    state: String,
    first_seen_game_day: u64,
    last_evaluated_game_day: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    active_trade_game_days: Option<u32>,
    reasons: Vec<String>,
}

#[derive(Serialize, Deserialize)]
struct CommodityRecordBinaryJson {
    schema_version: u32,
    key: CommodityKeyJson,
    state: String,
    first_seen_game_day: u64,
    last_evaluated_game_day: u64,
    active_trade_game_days: Option<u32>,
    reasons: Vec<String>,
}

impl From<CommodityRecordJson> for CommodityRecordBinaryJson {
    fn from(value: CommodityRecordJson) -> Self {
        Self {
            schema_version: value.schema_version,
            key: value.key,
            state: value.state,
            first_seen_game_day: value.first_seen_game_day,
            last_evaluated_game_day: value.last_evaluated_game_day,
            active_trade_game_days: value.active_trade_game_days,
            reasons: value.reasons,
        }
    }
}

impl From<CommodityRecordBinaryJson> for CommodityRecordJson {
    fn from(value: CommodityRecordBinaryJson) -> Self {
        Self {
            schema_version: value.schema_version,
            key: value.key,
            state: value.state,
            first_seen_game_day: value.first_seen_game_day,
            last_evaluated_game_day: value.last_evaluated_game_day,
            active_trade_game_days: value.active_trade_game_days,
            reasons: value.reasons,
        }
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IndexJson {
    schema_version: u32,
    index_id: String,
    display_name_key: String,
    kind: String,
    components: Vec<IndexComponentJson>,
    definition_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IndexComponentJson {
    instrument_id: String,
    weight_ppm: u32,
}

fn catalog_json(
    catalog: &ProductCatalogV1,
    record_schema_version: u32,
    json_schema_version: u32,
    include_active_trade_days: bool,
) -> ProductResult<CatalogJson> {
    let policy = catalog.registry().policy();
    let venue = catalog.registry().venue();
    let commodities = catalog
        .registry()
        .records()
        .values()
        .map(|record| {
            commodity_record_json(record, record_schema_version, include_active_trade_days)
        })
        .collect::<ProductResult<Vec<_>>>()?;
    let indices = catalog
        .indices()
        .values()
        .map(|index| index_json(index, record_schema_version))
        .collect::<ProductResult<Vec<_>>>()?;
    Ok(CatalogJson {
        schema_version: record_schema_version,
        json_schema_version,
        policy: PolicyJson {
            policy_id: policy.policy_id().to_owned(),
            minimum_history_game_days: policy.minimum_history_game_days(),
            minimum_active_trade_days: policy.minimum_active_trade_days(),
            minimum_production_markets: policy.minimum_production_markets(),
            minimum_demand_markets: policy.minimum_demand_markets(),
            minimum_economic_scale: policy.minimum_economic_scale(),
        },
        venue: VenueJson {
            venue_id: venue.venue_id().to_owned(),
            jurisdiction_id: venue.jurisdiction_id().to_owned(),
            prohibited_commodities: venue
                .prohibited_commodities()
                .iter()
                .map(|key| CommodityKeyJson {
                    source_mod_id: key.source_mod_id().to_owned(),
                    commodity_id: key.commodity_id().to_owned(),
                })
                .collect(),
            policy_hash: venue.policy_hash().to_owned(),
        },
        commodities,
        indices,
        state_hash: compute_catalog_hash(
            catalog,
            record_schema_version,
            include_active_trade_days,
        )?,
    })
}

fn commodity_record_json(
    record: &CommodityListingRecordV1,
    schema_version: u32,
    include_active_trade_days: bool,
) -> ProductResult<CommodityRecordJson> {
    Ok(CommodityRecordJson {
        schema_version,
        key: CommodityKeyJson {
            source_mod_id: record.key().source_mod_id().to_owned(),
            commodity_id: record.key().commodity_id().to_owned(),
        },
        state: record.state().persisted_name().to_owned(),
        first_seen_game_day: record.first_seen_game_day(),
        last_evaluated_game_day: record.last_evaluated_game_day(),
        active_trade_game_days: include_active_trade_days
            .then_some(record.active_trade_game_days()),
        reasons: record
            .reasons()
            .iter()
            .map(|reason| reason.persisted_name().to_owned())
            .collect(),
    })
}

fn index_json(index: &IndexDefinitionV1, schema_version: u32) -> ProductResult<IndexJson> {
    Ok(IndexJson {
        schema_version,
        index_id: index.index_id().to_owned(),
        display_name_key: index.display_name_key().to_owned(),
        kind: index.kind().persisted_name().to_owned(),
        components: index
            .components()
            .iter()
            .map(|component| IndexComponentJson {
                instrument_id: component.instrument_id().to_owned(),
                weight_ppm: component.weight_ppm(),
            })
            .collect(),
        definition_hash: index.definition_hash().to_owned(),
    })
}

fn rebuild_catalog(document: CatalogJson, current_schema: bool) -> ProductResult<ProductCatalogV1> {
    let policy = CommodityListingPolicyV1::new(
        document.policy.policy_id,
        document.policy.minimum_history_game_days,
        document.policy.minimum_active_trade_days,
        document.policy.minimum_production_markets,
        document.policy.minimum_demand_markets,
        document.policy.minimum_economic_scale,
    )?;
    let prohibited = document
        .venue
        .prohibited_commodities
        .into_iter()
        .map(rebuild_key)
        .collect::<ProductResult<Vec<_>>>()?;
    let venue = ExchangeVenuePolicyV1::new(
        document.venue.venue_id,
        document.venue.jurisdiction_id,
        prohibited,
    )?;
    if venue.policy_hash() != document.venue.policy_hash {
        return Err(error(
            ProductErrorCode::InvalidState,
            "venue policy hash mismatch",
        ));
    }
    let records = document
        .commodities
        .into_iter()
        .map(|record| rebuild_record(record, &policy, current_schema))
        .collect::<ProductResult<Vec<_>>>()?;
    let registry = CommodityRegistryV1::from_parts(policy, venue, records)?;
    let indices = document
        .indices
        .into_iter()
        .map(|index| rebuild_index(index, current_schema))
        .collect::<ProductResult<Vec<_>>>()?;
    ProductCatalogV1::new(registry, indices)
}

fn rebuild_key(value: CommodityKeyJson) -> ProductResult<CommodityKeyV1> {
    CommodityKeyV1::new(value.source_mod_id, value.commodity_id)
}

fn rebuild_record(
    value: CommodityRecordJson,
    policy: &CommodityListingPolicyV1,
    current_schema: bool,
) -> ProductResult<CommodityListingRecordV1> {
    let expected_schema = if current_schema { 2 } else { 1 };
    if value.schema_version != expected_schema {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity record schema version mismatch",
        ));
    }
    let reasons = value
        .reasons
        .iter()
        .map(|reason| CommodityListingReasonV1::from_persisted_name(reason))
        .collect::<ProductResult<Vec<_>>>()?;
    let state = CommodityListingStateV1::from_persisted_name(&value.state)?;
    let elapsed_days = value
        .last_evaluated_game_day
        .checked_sub(value.first_seen_game_day)
        .and_then(|days| days.checked_add(1))
        .ok_or_else(|| {
            error(
                ProductErrorCode::InvalidState,
                "commodity listing day range is invalid",
            )
        })?;
    let active_trade_game_days = match (current_schema, value.active_trade_game_days) {
        (true, Some(value)) => value,
        (false, None)
            if matches!(
                state,
                CommodityListingStateV1::Listed | CommodityListingStateV1::Candidate
            ) =>
        {
            u32::try_from(elapsed_days.min(u64::from(policy.minimum_active_trade_days()))).map_err(
                |_| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "legacy active trade days exceed u32",
                    )
                },
            )?
        }
        (false, None) => 0,
        _ => {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity active trade field does not match its schema",
            ));
        }
    };
    CommodityListingRecordV1::from_parts(
        PRODUCTS_SCHEMA_VERSION,
        rebuild_key(value.key)?,
        state,
        value.first_seen_game_day,
        value.last_evaluated_game_day,
        active_trade_game_days,
        reasons,
    )
}

fn rebuild_index(value: IndexJson, current_schema: bool) -> ProductResult<IndexDefinitionV1> {
    let expected_schema = if current_schema { 2 } else { 1 };
    if value.schema_version != expected_schema {
        return Err(error(
            ProductErrorCode::InvalidState,
            "index schema version mismatch",
        ));
    }
    let components = value
        .components
        .into_iter()
        .map(|component| IndexComponentV1::new(component.instrument_id, component.weight_ppm))
        .collect::<ProductResult<Vec<_>>>()?;
    let index = IndexDefinitionV1::new(
        value.index_id,
        value.display_name_key,
        IndexKindV1::from_persisted_name(&value.kind)?,
        components,
    )?;
    if index.definition_hash() != value.definition_hash {
        return Err(error(
            ProductErrorCode::InvalidState,
            "index definition hash mismatch",
        ));
    }
    Ok(index)
}

fn compute_catalog_hash(
    catalog: &ProductCatalogV1,
    schema_version: u32,
    include_active_trade_days: bool,
) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(if schema_version == 1 {
        CATALOG_HASH_DOMAIN_V1
    } else {
        CATALOG_HASH_DOMAIN_V2
    })
    .map_err(map_canonical)?;
    writer
        .unsigned_int("schemaVersion", schema_version)
        .map_err(map_canonical)?;
    let policy = catalog.registry().policy();
    tagged_text(&mut writer, "policyId", policy.policy_id())?;
    writer
        .unsigned_int("minimumHistoryGameDays", policy.minimum_history_game_days())
        .map_err(map_canonical)?;
    writer
        .unsigned_int("minimumActiveTradeDays", policy.minimum_active_trade_days())
        .map_err(map_canonical)?;
    writer
        .unsigned_int(
            "minimumProductionMarkets",
            policy.minimum_production_markets(),
        )
        .map_err(map_canonical)?;
    writer
        .unsigned_int("minimumDemandMarkets", policy.minimum_demand_markets())
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "minimumEconomicScale",
            i64::try_from(policy.minimum_economic_scale()).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "catalog policy economic scale",
                )
            })?,
        )
        .map_err(map_canonical)?;
    let venue = catalog.registry().venue();
    tagged_text(&mut writer, "venueId", venue.venue_id())?;
    tagged_text(&mut writer, "jurisdictionId", venue.jurisdiction_id())?;
    tagged_text(&mut writer, "venuePolicyHash", venue.policy_hash())?;
    writer
        .unsigned_int(
            "commodityRecordCount",
            u32::try_from(catalog.registry().records().len())
                .map_err(|_| error(ProductErrorCode::InvalidQuantity, "commodity record count"))?,
        )
        .map_err(map_canonical)?;
    for record in catalog.registry().records().values() {
        tagged_text(&mut writer, "commodityKey", &record.key().canonical_key())?;
        tagged_text(
            &mut writer,
            "commodityState",
            record.state().persisted_name(),
        )?;
        writer
            .signed_long(
                "commodityFirstSeenDay",
                i64::try_from(record.first_seen_game_day()).map_err(|_| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "commodity first-seen day",
                    )
                })?,
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "commodityLastEvaluatedDay",
                i64::try_from(record.last_evaluated_game_day()).map_err(|_| {
                    error(ProductErrorCode::InvalidQuantity, "commodity evaluated day")
                })?,
            )
            .map_err(map_canonical)?;
        if include_active_trade_days {
            writer
                .unsigned_int(
                    "commodityActiveTradeGameDays",
                    record.active_trade_game_days(),
                )
                .map_err(map_canonical)?;
        }
        let reasons = record
            .reasons()
            .iter()
            .map(|reason| reason.persisted_name())
            .collect::<Vec<_>>();
        writer
            .text_list("commodityReasons", &reasons)
            .map_err(map_canonical)?;
    }
    writer
        .unsigned_int(
            "indexCount",
            u32::try_from(catalog.indices().len())
                .map_err(|_| error(ProductErrorCode::InvalidQuantity, "index count"))?,
        )
        .map_err(map_canonical)?;
    for index in catalog.indices().values() {
        tagged_text(&mut writer, "indexId", index.index_id())?;
        tagged_text(&mut writer, "indexKind", index.kind().persisted_name())?;
        tagged_text(&mut writer, "indexDefinitionHash", index.definition_hash())?;
        for component in index.components() {
            tagged_text(
                &mut writer,
                "indexComponentInstrumentId",
                component.instrument_id(),
            )?;
            writer
                .unsigned_int("indexComponentWeightPpm", component.weight_ppm())
                .map_err(map_canonical)?;
        }
    }
    Ok(writer.finish_hex())
}

#[cfg(test)]
mod tests {
    use super::{
        decode_product_catalog, encode_legacy_product_catalog, encode_product_catalog,
        ProductCatalogSnapshotV1, ProductCatalogV1,
    };
    use crate::commodity::{
        CommodityKeyV1, CommodityListingPolicyV1, CommodityListingReasonV1,
        CommodityListingRecordV1, CommodityListingStateV1, CommodityRegistryV1,
    };
    use crate::index::{IndexComponentV1, IndexDefinitionV1, IndexKindV1};
    use crate::venue::ExchangeVenuePolicyV1;
    use crate::ProductErrorCode;
    use std::collections::BTreeMap;

    #[test]
    fn legacy_candidate_and_listed_records_restore_policy_active_day_floor(
    ) -> Result<(), Box<dyn std::error::Error>> {
        for state in [
            CommodityListingStateV1::Candidate,
            CommodityListingStateV1::Listed,
        ] {
            let policy = CommodityListingPolicyV1::current_default()?;
            let venue = ExchangeVenuePolicyV1::new(
                "sector-bourse".to_owned(),
                "core".to_owned(),
                Vec::new(),
            )?;
            let record = CommodityListingRecordV1::from_parts(
                2,
                CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?,
                state,
                0,
                29,
                0,
                vec![CommodityListingReasonV1::HistoryPending],
            )?;
            let registry = CommodityRegistryV1::from_parts(policy, venue, vec![record])?;
            let catalog = ProductCatalogV1::new(registry, Vec::new())?;
            let legacy = encode_legacy_product_catalog(&catalog)?;
            let migrated = decode_product_catalog(&legacy)?;
            let restored = migrated
                .catalog()
                .registry()
                .record(&CommodityKeyV1::new(
                    "vanilla".to_owned(),
                    "ore".to_owned(),
                )?)
                .ok_or("migrated record is missing")?;
            assert_eq!(restored.active_trade_game_days(), 20);
        }
        Ok(())
    }

    fn index_catalog() -> Result<ProductCatalogV1, Box<dyn std::error::Error>> {
        let policy = CommodityListingPolicyV1::current_default()?;
        let venue =
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?;
        let registry = CommodityRegistryV1::new(policy, venue);
        let index = IndexDefinitionV1::new(
            "sector-industry".to_owned(),
            "index.sector.industry".to_owned(),
            IndexKindV1::Industry,
            vec![
                IndexComponentV1::new("eq.legacy.alpha".to_owned(), 600_000)?,
                IndexComponentV1::new("sector-bourse:future:alpha".to_owned(), 400_000)?,
            ],
        )?;
        Ok(ProductCatalogV1::new(registry, vec![index])?)
    }

    #[test]
    fn rekey_company_catalog_rebuilds_index_definition_and_round_trips(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = ProductCatalogSnapshotV1::new(index_catalog()?)?;
        let mappings =
            BTreeMap::from([("eq.legacy.alpha".to_owned(), "eq.portable.alpha".to_owned())]);
        let migrated = source.rekey_company_catalog(&mappings)?;

        let old_index = source
            .catalog()
            .indices()
            .get("sector-industry")
            .ok_or("source index is missing")?;
        let new_index = migrated
            .catalog()
            .indices()
            .get("sector-industry")
            .ok_or("migrated index is missing")?;
        assert_ne!(source.state_hash(), migrated.state_hash());
        assert_ne!(old_index.definition_hash(), new_index.definition_hash());
        assert_eq!(
            new_index
                .components()
                .iter()
                .map(IndexComponentV1::instrument_id)
                .collect::<Vec<_>>(),
            vec!["eq.portable.alpha", "sector-bourse:future:alpha"]
        );
        assert_eq!(
            old_index
                .components()
                .iter()
                .map(IndexComponentV1::instrument_id)
                .collect::<Vec<_>>(),
            vec!["eq.legacy.alpha", "sector-bourse:future:alpha"]
        );

        let encoded = encode_product_catalog(migrated.catalog())?;
        assert_eq!(decode_product_catalog(&encoded)?, migrated);
        Ok(())
    }

    #[test]
    fn rekey_company_catalog_fails_closed_for_missing_chained_or_colliding_mappings(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = ProductCatalogSnapshotV1::new(index_catalog()?)?;
        let missing = source.rekey_company_catalog(&BTreeMap::new());
        assert_eq!(
            missing.err().map(|failure| failure.code()),
            Some(ProductErrorCode::UnknownComponent)
        );

        let chained = BTreeMap::from([
            ("eq.legacy.alpha".to_owned(), "eq.portable.alpha".to_owned()),
            ("eq.portable.alpha".to_owned(), "eq.final.alpha".to_owned()),
        ]);
        assert_eq!(
            source
                .rekey_company_catalog(&chained)
                .err()
                .map(|failure| failure.code()),
            Some(ProductErrorCode::InvalidState)
        );

        let source_with_two_equities = {
            let policy = CommodityListingPolicyV1::current_default()?;
            let venue = ExchangeVenuePolicyV1::new(
                "sector-bourse".to_owned(),
                "core".to_owned(),
                Vec::new(),
            )?;
            let registry = CommodityRegistryV1::new(policy, venue);
            ProductCatalogSnapshotV1::new(ProductCatalogV1::new(
                registry,
                vec![IndexDefinitionV1::new(
                    "sector-duplicate".to_owned(),
                    "index.sector.duplicate".to_owned(),
                    IndexKindV1::Industry,
                    vec![
                        IndexComponentV1::new("eq.legacy.alpha".to_owned(), 500_000)?,
                        IndexComponentV1::new("eq.legacy.beta".to_owned(), 500_000)?,
                    ],
                )?],
            )?)?
        };
        let collision = BTreeMap::from([
            (
                "eq.legacy.alpha".to_owned(),
                "eq.portable.shared".to_owned(),
            ),
            ("eq.legacy.beta".to_owned(), "eq.portable.shared".to_owned()),
        ]);
        assert_eq!(
            source_with_two_equities
                .rekey_company_catalog(&collision)
                .err()
                .map(|failure| failure.code()),
            Some(ProductErrorCode::ComponentMismatch)
        );
        Ok(())
    }
}
