//! Sector Bourse 指数和商品产品的共享领域合同。
//! 边界：本 crate 只处理不可变产品身份、上市策略、状态和指数计算，不读取游戏市场、
//! 不写账本、不创建订单，也不持久化 live runtime。
//! 风险：商品发现、市场合法性和交易所法域只能由调用方提供可审计输入；未知来源必须
//! 保留为不可交易状态，不能根据显示名猜测。
//!
//! 最近修改：2026-12-08 13:45:15 +08:00

#![deny(missing_docs)]

mod catalog;
mod catalog_observation;
mod commodity;
mod commodity_contract_book;
mod commodity_margin;
mod contract;
mod index;
mod quote;
mod venue;

pub use catalog::{
    decode_product_catalog, decode_product_catalog_binary, encode_product_catalog,
    encode_product_catalog_binary, ProductCatalogSnapshotV1, ProductCatalogV1,
    MAX_PRODUCT_CATALOG_BYTES,
};
pub use catalog_observation::CommodityCatalogObservationV1;
pub use commodity::{
    CommodityContractV1, CommodityKeyV1, CommodityListingPolicyV1, CommodityListingReasonV1,
    CommodityListingRecordV1, CommodityListingStateV1, CommodityObservationV1, CommodityRegistryV1,
};
pub use commodity_contract_book::{
    decode_commodity_contract_book, decode_commodity_contract_book_binary,
    encode_commodity_contract_book, encode_commodity_contract_book_binary,
    CommodityCashflowIntentV1, CommodityCashflowKindV1, CommodityCloseCommandV1,
    CommodityCommandReceiptV1, CommodityContractBookSnapshotV1, CommodityContractBookV1,
    CommodityContractPositionV1, CommodityExpireToCashCommandV1, CommodityExpiryOutcomeV1,
    CommodityExpirySettlementV1, CommodityMarkOutcomeV1, CommodityMarkToMarketCommandV1,
    CommodityMutationStatusV1, CommodityOpenCommandV1, CommodityPositionMarkV1,
    CommodityPositionSideV1, CommoditySettlementMarkV1, CommodityTradeOutcomeV1,
    COMMODITY_CONTRACT_BOOK_CANONICAL_VERSION, COMMODITY_CONTRACT_BOOK_SCHEMA_VERSION,
    MAX_COMMODITY_CONTRACT_BOOK_BYTES,
};
pub use commodity_margin::{commodity_notional, CommodityMarginPolicyV1};
pub use contract::CommodityContractPolicyV1;
pub use index::{IndexComponentPriceV1, IndexComponentV1, IndexDefinitionV1, IndexKindV1};
pub use quote::{
    decode_commodity_quotes, decode_commodity_quotes_binary, encode_commodity_quotes,
    encode_commodity_quotes_binary, CommodityDailyBarV1, CommodityMarketQuoteV1,
    CommodityQuoteApplyResultV1, CommodityQuoteRegistryV1, CommodityQuoteSeriesV1,
    CommodityQuoteSnapshotV1, CommodityQuoteV1,
};
pub use venue::{CommodityAccessV1, ExchangeVenuePolicyV1};

use std::error::Error;
use std::fmt::{Display, Formatter};

/// 当前产品域 schema 版本。
pub const PRODUCTS_SCHEMA_VERSION: u32 = 2;

/// 商品公开报价状态的独立 schema 版本。
pub const COMMODITY_QUOTE_SCHEMA_VERSION: u32 = 1;

/// 产品域稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ProductErrorCode {
    /// 标识符为空、过长或包含非法字符。
    InvalidIdentifier,
    /// 数值超出允许范围或组合无效。
    InvalidQuantity,
    /// 策略阈值或权重无效。
    InvalidPolicy,
    /// 产品状态或时间顺序不允许当前操作。
    InvalidState,
    /// 输入引用未知产品或组件。
    UnknownComponent,
    /// 同一产品的输入集合不完整或重复。
    ComponentMismatch,
    /// 规范哈希编码失败。
    HashEncoding,
}

/// 产品域的结构化失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductError {
    code: ProductErrorCode,
    diagnostic: String,
}

impl ProductError {
    pub(crate) fn new(code: ProductErrorCode, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> ProductErrorCode {
        self.code
    }

    /// 返回面向诊断的错误文本；该文本不进入玩家本地化。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for ProductError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl Error for ProductError {}

pub(crate) type ProductResult<T> = Result<T, ProductError>;

pub(crate) fn error(code: ProductErrorCode, diagnostic: impl Into<String>) -> ProductError {
    ProductError::new(code, diagnostic)
}

pub(crate) fn require_lower_identifier(
    value: String,
    field: &'static str,
    maximum: usize,
) -> ProductResult<String> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| {
            byte.is_ascii_lowercase() || byte.is_ascii_digit() || matches!(byte, b'-' | b'.' | b'_')
        })
    {
        return Err(error(
            ProductErrorCode::InvalidIdentifier,
            format!("{field} must be a bounded lowercase ASCII identifier"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_visible_identifier(
    value: String,
    field: &'static str,
    maximum: usize,
) -> ProductResult<String> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(error(
            ProductErrorCode::InvalidIdentifier,
            format!("{field} must be bounded visible ASCII without spaces"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_non_negative_u64(value: u64, field: &'static str) -> ProductResult<u64> {
    if value > 9_223_372_036_854_775_807 {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            format!("{field} exceeds Java long"),
        ));
    }
    Ok(value)
}

pub(crate) fn tagged_text(
    writer: &mut sxb_canonical::CanonicalWriter,
    tag: &str,
    value: &str,
) -> ProductResult<()> {
    writer.text(tag).map_err(map_canonical)?;
    writer.text(value).map_err(map_canonical)
}

pub(crate) fn map_canonical(error: sxb_canonical::CanonicalError) -> ProductError {
    ProductError::new(ProductErrorCode::HashEncoding, error.to_string())
}
