//! 指数成分、权重和确定性水平计算。
//! 本模块只使用调用方提供的已提交价格，不读取市场对象，也不决定指数何时挂牌或停编。
//! 组件权重固定为百万分率并必须精确归一；势力指数默认只读，不能误生成为可交易产品。
//!
//! 最近修改：2026-12-08 13:37:25 +08:00

use crate::{
    error, map_canonical, require_lower_identifier, require_visible_identifier, tagged_text,
    ProductErrorCode, ProductResult, PRODUCTS_SCHEMA_VERSION,
};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_types::Price;

const INDEX_DEFINITION_DOMAIN: &str = "SXB_INDEX_DEFINITION_V1";
const WEIGHT_DENOMINATOR: i128 = 1_000_000;

/// 指数产品类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum IndexKindV1 {
    /// 全市场综合指数。
    Composite,
    /// 行业指数。
    Industry,
    /// 势力经济指数，只读且不生成可交易产品。
    FactionReadOnly,
}

impl IndexKindV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Composite => "COMPOSITE",
            Self::Industry => "INDUSTRY",
            Self::FactionReadOnly => "FACTION_READ_ONLY",
        }
    }

    /// 从严格持久化名称恢复指数类别。
    pub fn from_persisted_name(value: &str) -> ProductResult<Self> {
        match value {
            "COMPOSITE" => Ok(Self::Composite),
            "INDUSTRY" => Ok(Self::Industry),
            "FACTION_READ_ONLY" => Ok(Self::FactionReadOnly),
            _ => Err(error(ProductErrorCode::InvalidState, "unknown index kind")),
        }
    }
}

/// 单个指数成分和其百万分率权重。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndexComponentV1 {
    instrument_id: String,
    weight_ppm: u32,
}

impl IndexComponentV1 {
    /// 创建一个指数成分。
    pub fn new(instrument_id: String, weight_ppm: u32) -> ProductResult<Self> {
        if weight_ppm == 0
            || weight_ppm
                > u32::try_from(WEIGHT_DENOMINATOR).map_err(|_| {
                    error(
                        ProductErrorCode::InvalidPolicy,
                        "weight denominator exceeds u32",
                    )
                })?
        {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "index component weight must be positive and at most one million ppm",
            ));
        }
        Ok(Self {
            instrument_id: require_visible_identifier(
                instrument_id,
                "indexComponentInstrumentId",
                128,
            )?,
            weight_ppm,
        })
    }

    /// 返回成分标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 按公司目录股票主键映射重建指数成分。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> ProductResult<Self> {
        Self::new(
            map_company_instrument(&self.instrument_id, instrument_ids)?,
            self.weight_ppm,
        )
    }

    /// 返回百万分率权重。
    #[must_use]
    pub const fn weight_ppm(&self) -> u32 {
        self.weight_ppm
    }
}

/// 定义一组可交易或只读指数。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndexDefinitionV1 {
    schema_version: u32,
    index_id: String,
    display_name_key: String,
    kind: IndexKindV1,
    components: Vec<IndexComponentV1>,
    definition_hash: String,
}

impl IndexDefinitionV1 {
    /// 创建一个指数定义；成分会按标的身份稳定排序。
    pub fn new(
        index_id: String,
        display_name_key: String,
        kind: IndexKindV1,
        mut components: Vec<IndexComponentV1>,
    ) -> ProductResult<Self> {
        if components.is_empty() {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "index must contain at least one component",
            ));
        }
        components.sort_by(|left, right| left.instrument_id.cmp(&right.instrument_id));
        if components
            .windows(2)
            .any(|pair| pair[0].instrument_id == pair[1].instrument_id)
        {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "index components contain duplicate instrument identities",
            ));
        }
        let total_weight = components
            .iter()
            .try_fold(0_u32, |total, component| {
                total.checked_add(component.weight_ppm)
            })
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidPolicy,
                    "index weight total overflow",
                )
            })?;
        if i128::from(total_weight) != WEIGHT_DENOMINATOR {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "index component weights must sum to one million ppm",
            ));
        }
        let mut definition = Self {
            schema_version: PRODUCTS_SCHEMA_VERSION,
            index_id: require_lower_identifier(index_id, "indexId", 96)?,
            display_name_key: require_visible_identifier(display_name_key, "displayNameKey", 160)?,
            kind,
            components,
            definition_hash: String::new(),
        };
        definition.definition_hash = definition.compute_hash()?;
        Ok(definition)
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回指数身份。
    #[must_use]
    pub fn index_id(&self) -> &str {
        &self.index_id
    }

    /// 返回显示资源键。
    #[must_use]
    pub fn display_name_key(&self) -> &str {
        &self.display_name_key
    }

    /// 返回指数类别。
    #[must_use]
    pub const fn kind(&self) -> IndexKindV1 {
        self.kind
    }

    /// 返回稳定排序后的成分。
    #[must_use]
    pub fn components(&self) -> &[IndexComponentV1] {
        &self.components
    }

    /// 返回定义规范哈希。
    #[must_use]
    pub fn definition_hash(&self) -> &str {
        &self.definition_hash
    }

    /// 按公司目录股票主键映射重建指数定义并派生新的定义哈希。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> ProductResult<Self> {
        let components = self
            .components
            .iter()
            .map(|component| component.rekey_company_catalog(instrument_ids))
            .collect::<ProductResult<Vec<_>>>()?;
        Self::new(
            self.index_id.clone(),
            self.display_name_key.clone(),
            self.kind,
            components,
        )
    }

    /// 判断该指数是否存在可交易产品。
    #[must_use]
    pub const fn is_tradable_product(&self) -> bool {
        !matches!(self.kind, IndexKindV1::FactionReadOnly)
    }

    /// 使用已提交价格计算指数水平。
    ///
    /// 只接受与定义完全一致的成分集合；缺少、额外、重复或价格非正的输入全部拒绝。
    pub fn calculate_level(&self, prices: &[IndexComponentPriceV1]) -> ProductResult<Price> {
        if prices.len() != self.components.len() {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "index price count differs from definition components",
            ));
        }
        let mut by_id = BTreeMap::new();
        for value in prices {
            if by_id.insert(value.instrument_id(), value.price()).is_some() {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "index prices contain duplicate instrument identities",
                ));
            }
        }
        let mut weighted_sum = 0_i128;
        for component in &self.components {
            let price = by_id.get(component.instrument_id()).ok_or_else(|| {
                error(
                    ProductErrorCode::UnknownComponent,
                    "index price is missing a definition component",
                )
            })?;
            let price_raw = i128::from(price.raw());
            let weighted = price_raw
                .checked_mul(i128::from(component.weight_ppm))
                .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "index weighted price"))?;
            weighted_sum = weighted_sum
                .checked_add(weighted)
                .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "index weighted sum"))?;
        }
        if weighted_sum <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "index level must be positive",
            ));
        }
        let level_raw = weighted_sum
            .checked_div(WEIGHT_DENOMINATOR)
            .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, "index level divisor"))?;
        let level_raw = i64::try_from(level_raw).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "index level exceeds Java long",
            )
        })?;
        Price::from_raw(level_raw)
            .map_err(|_| error(ProductErrorCode::InvalidQuantity, "index level is invalid"))
    }

    fn compute_hash(&self) -> ProductResult<String> {
        let mut writer = CanonicalWriter::new(INDEX_DEFINITION_DOMAIN).map_err(map_canonical)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "indexId", &self.index_id)?;
        tagged_text(&mut writer, "displayNameKey", &self.display_name_key)?;
        tagged_text(&mut writer, "kind", self.kind.persisted_name())?;
        writer
            .unsigned_int(
                "componentCount",
                u32::try_from(self.components.len()).map_err(|_| {
                    error(ProductErrorCode::InvalidQuantity, "index component count")
                })?,
            )
            .map_err(map_canonical)?;
        for component in &self.components {
            tagged_text(
                &mut writer,
                "componentInstrumentId",
                &component.instrument_id,
            )?;
            writer
                .unsigned_int("componentWeightPpm", component.weight_ppm)
                .map_err(map_canonical)?;
        }
        Ok(writer.finish_hex())
    }
}

fn map_company_instrument(
    legacy_instrument_id: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> ProductResult<String> {
    let Some(target) = instrument_ids.get(legacy_instrument_id) else {
        if legacy_instrument_id.starts_with("equity:") || legacy_instrument_id.starts_with("eq.") {
            return Err(error(
                ProductErrorCode::UnknownComponent,
                "missing company catalog mapping for index component instrumentId",
            ));
        }
        return Ok(legacy_instrument_id.to_owned());
    };
    if let Some(next) = instrument_ids.get(target) {
        if next != target {
            return Err(error(
                ProductErrorCode::InvalidState,
                "index component instrumentId mapping is chained",
            ));
        }
    }
    Ok(target.clone())
}

/// 一个指数成分的已提交价格。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndexComponentPriceV1 {
    instrument_id: String,
    price: Price,
}

impl IndexComponentPriceV1 {
    /// 创建成分价格。
    pub fn new(instrument_id: String, price: Price) -> ProductResult<Self> {
        if price.raw() <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "index component price must be positive",
            ));
        }
        Ok(Self {
            instrument_id: require_visible_identifier(
                instrument_id,
                "indexComponentPriceInstrumentId",
                128,
            )?,
            price,
        })
    }

    /// 返回成分标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回已提交价格。
    #[must_use]
    pub const fn price(&self) -> Price {
        self.price
    }
}
