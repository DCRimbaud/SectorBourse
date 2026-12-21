//! Rust 权威存档中的 HISTORY 域 owner payload。
//!
//! 载荷把完整 live 现金股票运行时规范快照绑定到一个 generation，可选保留旧版 HISTORY 证据，
//! 并记录 live、product catalog、商品报价、基金与分红子载荷及各自哈希。没有产品目录时保持
//! v1 兼容；有目录时使用 v2；有商品报价时使用 v3；有基金状态书时使用 v4；有基金运行时 owner 时
//! 使用 v5。v5 必须同时携带同一基金状态书和 runtime，防止服务时钟/NAV 游标与基金订单身份分离。
//! 分红 runtime 使用 v6，可独立于可选产品/基金状态持久化；所有子载荷哈希与逐字节规范重编码都闭合。
//! 解码必须重建全部子载荷、复核 payload/state hash 和 provenance；当前格式要求逐字节规范重编码
//! 一致，v6 内嵌的规范 v1 分红子载荷则按当前 owner 语义迁移并保留原哈希校验。
//!
//! 本模块不写物理 StateStore、不访问文件、JNI 或游戏 API。HISTORY 暂存执行 owner 状态是过渡
//! 组合决定；拆分专用 RUNTIME 域会触发 schema 迁移。
//!
//! 最近修改：2026-12-22

use crate::generation_assembly::decode_legacy_history_part_only;
use crate::{
    decode_live_cash_stock_snapshot, encode_live_cash_stock_snapshot, ApplicationError,
    ApplicationErrorCode, CompanyCatalogRustRekeyV1, LegacyHistoryPartV1, LiveCashStockSnapshotV1,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    decode_dividend_runtime_snapshot, encode_dividend_runtime_snapshot, DividendRuntimeOwnerV1,
};
use sxb_funds::{
    decode_fund_book, decode_fund_runtime_snapshot, encode_fund_book, encode_fund_runtime_snapshot,
    FundBookV1, FundRuntimeOwnerV1,
};
use sxb_products::{
    decode_commodity_quotes, decode_product_catalog, encode_commodity_quotes,
    encode_product_catalog, CommodityQuoteSnapshotV1, ProductCatalogSnapshotV1,
};
use sxb_types::GenerationId;

const SCHEMA_VERSION_V1: u32 = 1;
const CANONICAL_ENCODING_VERSION_V1: u32 = 1;
const SCHEMA_VERSION_V2: u32 = 2;
const CANONICAL_ENCODING_VERSION_V2: u32 = 2;
const SCHEMA_VERSION_V3: u32 = 3;
const CANONICAL_ENCODING_VERSION_V3: u32 = 3;
const SCHEMA_VERSION_V4: u32 = 4;
const CANONICAL_ENCODING_VERSION_V4: u32 = 4;
const SCHEMA_VERSION_V5: u32 = 5;
const CANONICAL_ENCODING_VERSION_V5: u32 = 5;
const SCHEMA_VERSION_V6: u32 = 6;
const CANONICAL_ENCODING_VERSION_V6: u32 = 6;
const MAX_CANONICAL_BYTES: usize = 256 * 1024 * 1024;
const OWNER_KIND: &str = "RUST_AUTHORITY_LIVE_HISTORY_V1";
const OWNER_HASH_DOMAIN: &str = "SXB_RUST_AUTHORITY_HISTORY_OWNER_V1";

/// 绑定到 generation 的 HISTORY 载荷，承载完整 live 运行时状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RustAuthorityHistoryOwnerV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: GenerationId,
    live_runtime: LiveCashStockSnapshotV1,
    live_runtime_payload: String,
    live_runtime_payload_hash: String,
    product_catalog: Option<ProductCatalogSnapshotV1>,
    product_catalog_payload: Option<String>,
    product_catalog_payload_hash: Option<String>,
    product_quotes: Option<CommodityQuoteSnapshotV1>,
    product_quote_payload: Option<String>,
    product_quote_payload_hash: Option<String>,
    fund_book: Option<FundBookV1>,
    fund_book_payload: Option<String>,
    fund_book_payload_hash: Option<String>,
    fund_runtime: Option<FundRuntimeOwnerV1>,
    fund_runtime_payload: Option<String>,
    fund_runtime_payload_hash: Option<String>,
    dividend_runtime: Option<DividendRuntimeOwnerV1>,
    dividend_runtime_payload: Option<String>,
    dividend_runtime_payload_hash: Option<String>,
    legacy_history: Option<LegacyHistoryPartV1>,
    legacy_history_payload: Option<String>,
    legacy_history_payload_hash: Option<String>,
    owner_hash: String,
}

impl RustAuthorityHistoryOwnerV1 {
    /// 把完整 live 运行时和可选旧版 HISTORY 载荷绑定到保存 generation。
    pub fn new(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        Self::new_internal(
            generation_id,
            live_runtime,
            None,
            None,
            None,
            None,
            None,
            legacy_history_source,
        )
    }

    /// 把产品目录快照一并绑定到保存 generation。
    ///
    /// 目录存在时使用 HISTORY owner v2；旧的无目录载荷继续编码为 v1，避免无谓破坏旧档。
    pub fn new_with_product_catalog(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        product_catalog: ProductCatalogSnapshotV1,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        Self::new_internal(
            generation_id,
            live_runtime,
            Some(product_catalog),
            None,
            None,
            None,
            None,
            legacy_history_source,
        )
    }

    /// 把产品目录和商品报价快照一并绑定到保存 generation。
    ///
    /// 报价存在时必须使用 HISTORY owner v3；目录单独存在时保持 v2。
    pub fn new_with_product_state(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        product_catalog: ProductCatalogSnapshotV1,
        product_quotes: CommodityQuoteSnapshotV1,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        Self::new_internal(
            generation_id,
            live_runtime,
            Some(product_catalog),
            Some(product_quotes),
            None,
            None,
            None,
            legacy_history_source,
        )
    }

    /// 把产品状态和基金状态一并绑定到保存 generation。
    pub fn new_with_fund_book(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        product_catalog: ProductCatalogSnapshotV1,
        product_quotes: CommodityQuoteSnapshotV1,
        fund_book: FundBookV1,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        Self::new_internal(
            generation_id,
            live_runtime,
            Some(product_catalog),
            Some(product_quotes),
            Some(fund_book),
            None,
            None,
            legacy_history_source,
        )
    }

    /// 把基金状态书及其运行时 owner 一并绑定到保存 generation。
    ///
    /// runtime 必须嵌入同一个 `FundBook` 值；不一致会在编码前 fail closed。使用 HISTORY v5。
    pub fn new_with_fund_runtime(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        product_catalog: ProductCatalogSnapshotV1,
        product_quotes: CommodityQuoteSnapshotV1,
        fund_book: FundBookV1,
        fund_runtime: FundRuntimeOwnerV1,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        if fund_runtime.book() != &fund_book {
            return Err(failure(
                "fund runtime embedded book differs from the HISTORY fund book",
            ));
        }
        Self::new_internal(
            generation_id,
            live_runtime,
            Some(product_catalog),
            Some(product_quotes),
            Some(fund_book),
            Some(fund_runtime),
            None,
            legacy_history_source,
        )
    }

    /// 把基金 runtime 和 NPC 分红 runtime 一并绑定到保存 generation。
    ///
    /// 使用 HISTORY v6；分红 runtime 可与基金 runtime 同时存在，也可单独存在，但产品
    /// catalog/quotes 仍必须先通过 v2/v3 数据闭合。旧 v1-v5 解码路径不变。
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_fund_runtime_and_dividend_runtime(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        product_catalog: ProductCatalogSnapshotV1,
        product_quotes: CommodityQuoteSnapshotV1,
        fund_book: Option<FundBookV1>,
        fund_runtime: Option<FundRuntimeOwnerV1>,
        dividend_runtime: DividendRuntimeOwnerV1,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        if fund_runtime.is_some() != fund_book.is_some() {
            return Err(failure(
                "HISTORY v6 fund runtime and fund book must be present together",
            ));
        }
        if let (Some(runtime), Some(book)) = (fund_runtime.as_ref(), fund_book.as_ref()) {
            if runtime.book() != book {
                return Err(failure(
                    "fund runtime embedded book differs from the HISTORY fund book",
                ));
            }
        }
        Self::new_internal(
            generation_id,
            live_runtime,
            Some(product_catalog),
            Some(product_quotes),
            fund_book,
            fund_runtime,
            Some(dividend_runtime),
            legacy_history_source,
        )
    }

    /// 只绑定完整 live 运行时和分红 runtime；不要求可选产品目录或基金状态存在。
    pub fn new_with_dividend_runtime(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        dividend_runtime: DividendRuntimeOwnerV1,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        Self::new_internal(
            generation_id,
            live_runtime,
            None,
            None,
            None,
            None,
            Some(dividend_runtime),
            legacy_history_source,
        )
    }

    /// 按各可选 side domain 的显式集合构造 HISTORY owner，闭合检查统一在内部完成。
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_side_domains(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        product_catalog: Option<ProductCatalogSnapshotV1>,
        product_quotes: Option<CommodityQuoteSnapshotV1>,
        fund_book: Option<FundBookV1>,
        fund_runtime: Option<FundRuntimeOwnerV1>,
        dividend_runtime: Option<DividendRuntimeOwnerV1>,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        Self::new_internal(
            generation_id,
            live_runtime,
            product_catalog,
            product_quotes,
            fund_book,
            fund_runtime,
            dividend_runtime,
            legacy_history_source,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn new_internal(
        generation_id: GenerationId,
        live_runtime: LiveCashStockSnapshotV1,
        product_catalog: Option<ProductCatalogSnapshotV1>,
        product_quotes: Option<CommodityQuoteSnapshotV1>,
        fund_book: Option<FundBookV1>,
        fund_runtime: Option<FundRuntimeOwnerV1>,
        dividend_runtime: Option<DividendRuntimeOwnerV1>,
        legacy_history_source: Option<&str>,
    ) -> Result<Self, ApplicationError> {
        if live_runtime.generation_id() != generation_id {
            return Err(failure(format!(
                "live runtime generation mismatch: expected {generation_id}, actual {}",
                live_runtime.generation_id()
            )));
        }
        let live_runtime_payload = encode_live_cash_stock_snapshot(&live_runtime)
            .map_err(|error| failure(format!("live runtime encoding failed: {error}")))?;
        let live_runtime_payload_hash = sha256_hex(live_runtime_payload.as_bytes());
        let (product_catalog_payload, product_catalog_payload_hash) = match product_catalog.as_ref()
        {
            Some(catalog) => {
                let payload = encode_product_catalog(catalog.catalog()).map_err(|error| {
                    failure(format!("product catalog encoding failed: {error}"))
                })?;
                let hash = sha256_hex(payload.as_bytes());
                (Some(payload), Some(hash))
            }
            None => (None, None),
        };
        if product_quotes.is_some() && product_catalog.is_none() {
            return Err(failure(
                "product quote snapshot requires a product catalog snapshot",
            ));
        }
        if fund_book.is_some() && (product_catalog.is_none() || product_quotes.is_none()) {
            return Err(failure(
                "fund book requires product catalog and product quote snapshots",
            ));
        }
        if fund_runtime.is_some() && fund_book.is_none() {
            return Err(failure("fund runtime requires a fund book snapshot"));
        }
        if let Some(runtime) = fund_runtime.as_ref() {
            let book = fund_book
                .as_ref()
                .ok_or_else(|| failure("fund runtime is missing its fund book"))?;
            if runtime.book() != book {
                return Err(failure(
                    "fund runtime embedded book differs from the HISTORY fund book",
                ));
            }
        }
        let (product_quote_payload, product_quote_payload_hash) = match product_quotes.as_ref() {
            Some(quotes) => {
                let payload = encode_commodity_quotes(quotes).map_err(|error| {
                    failure(format!("product quote snapshot encoding failed: {error}"))
                })?;
                let hash = sha256_hex(payload.as_bytes());
                (Some(payload), Some(hash))
            }
            None => (None, None),
        };
        let (fund_book_payload, fund_book_payload_hash) = match fund_book.as_ref() {
            Some(book) => {
                let payload = encode_fund_book(book)
                    .map_err(|error| failure(format!("fund book encoding failed: {error}")))?;
                let hash = sha256_hex(payload.as_bytes());
                (Some(payload), Some(hash))
            }
            None => (None, None),
        };
        let (fund_runtime_payload, fund_runtime_payload_hash) = match fund_runtime.as_ref() {
            Some(runtime) => {
                let payload = encode_fund_runtime_snapshot(runtime)
                    .map_err(|error| failure(format!("fund runtime encoding failed: {error}")))?;
                let hash = sha256_hex(payload.as_bytes());
                (Some(payload), Some(hash))
            }
            None => (None, None),
        };
        let (dividend_runtime_payload, dividend_runtime_payload_hash) =
            match dividend_runtime.as_ref() {
                Some(runtime) => {
                    let payload = encode_dividend_runtime_snapshot(runtime).map_err(|error| {
                        failure(format!("dividend runtime encoding failed: {error}"))
                    })?;
                    let hash = sha256_hex(payload.as_bytes());
                    (Some(payload), Some(hash))
                }
                None => (None, None),
            };
        let (legacy_history, legacy_history_payload, legacy_history_payload_hash) =
            match legacy_history_source {
                Some(source) => {
                    let value = decode_legacy_history_part_only(source)?;
                    let payload = value.source().to_owned();
                    let hash = sha256_hex(payload.as_bytes());
                    (Some(value), Some(payload), Some(hash))
                }
                None => (None, None, None),
            };
        let mut value = Self {
            schema_version: if dividend_runtime.is_some() {
                SCHEMA_VERSION_V6
            } else if fund_runtime.is_some() {
                SCHEMA_VERSION_V5
            } else if fund_book.is_some() {
                SCHEMA_VERSION_V4
            } else if product_quotes.is_some() {
                SCHEMA_VERSION_V3
            } else if product_catalog.is_some() {
                SCHEMA_VERSION_V2
            } else {
                SCHEMA_VERSION_V1
            },
            canonical_encoding_version: if dividend_runtime.is_some() {
                CANONICAL_ENCODING_VERSION_V6
            } else if fund_runtime.is_some() {
                CANONICAL_ENCODING_VERSION_V5
            } else if fund_book.is_some() {
                CANONICAL_ENCODING_VERSION_V4
            } else if product_quotes.is_some() {
                CANONICAL_ENCODING_VERSION_V3
            } else if product_catalog.is_some() {
                CANONICAL_ENCODING_VERSION_V2
            } else {
                CANONICAL_ENCODING_VERSION_V1
            },
            generation_id,
            live_runtime,
            live_runtime_payload,
            live_runtime_payload_hash,
            product_catalog,
            product_catalog_payload,
            product_catalog_payload_hash,
            product_quotes,
            product_quote_payload,
            product_quote_payload_hash,
            fund_book,
            fund_book_payload,
            fund_book_payload_hash,
            fund_runtime,
            fund_runtime_payload,
            fund_runtime_payload_hash,
            dividend_runtime,
            dividend_runtime_payload,
            dividend_runtime_payload_hash,
            legacy_history,
            legacy_history_payload,
            legacy_history_payload_hash,
            owner_hash: String::new(),
        };
        value.owner_hash = value.compute_owner_hash()?;
        let encoded = value.encode()?;
        check_size(encoded.len())?;
        Ok(value)
    }

    /// 按公司目录迁移映射重建完整 HISTORY owner 与全部可选子载荷并严格回读。
    pub fn rekey_company_catalog(
        &self,
        rekey: &CompanyCatalogRustRekeyV1,
    ) -> Result<Self, ApplicationError> {
        rekey.validate().map_err(|error| {
            failure(format!(
                "company catalog migration mapping is invalid: {error}"
            ))
        })?;
        let product_catalog = self
            .product_catalog
            .as_ref()
            .map(|catalog| {
                catalog
                    .rekey_company_catalog(&rekey.instrument_ids)
                    .map_err(|error| {
                        failure(format!(
                            "HISTORY product catalog company migration failed: {error}"
                        ))
                    })
            })
            .transpose()?;
        let dividend_rekey = self
            .dividend_runtime
            .as_ref()
            .map(|runtime| {
                runtime
                    .rekey_company_catalog(&rekey.company_ids, &rekey.instrument_ids)
                    .map_err(|error| {
                        failure(format!(
                            "HISTORY dividend runtime company migration failed: {error}"
                        ))
                    })
            })
            .transpose()?;
        let empty = BTreeMap::new();
        let (claim_ids, payment_item_identities) = dividend_rekey
            .as_ref()
            .map(|migrated| (migrated.claim_ids(), migrated.payment_item_identities()))
            .unwrap_or((&empty, &empty));
        let live_runtime = self
            .live_runtime
            .rekey_company_catalog_with_dividend_identities(
                rekey,
                claim_ids,
                payment_item_identities,
            )
            .map_err(|error| {
                failure(format!(
                    "HISTORY live runtime company migration failed: {error}"
                ))
            })?;
        let dividend_runtime = dividend_rekey.map(|migrated| migrated.owner().clone());
        let candidate = Self::new_internal(
            self.generation_id,
            live_runtime,
            product_catalog,
            self.product_quotes.clone(),
            self.fund_book.clone(),
            self.fund_runtime.clone(),
            dividend_runtime,
            self.legacy_history_payload.as_deref(),
        )?;
        let encoded = candidate.encode()?;
        let verified = Self::decode_standalone(&encoded)?;
        if verified != candidate {
            return Err(failure(
                "rekeyed HISTORY owner strict readback differs from candidate",
            ));
        }
        Ok(verified)
    }

    /// 解码一个精确规范 HISTORY owner 且要求预期代。
    pub fn decode(
        source: &str,
        expected_generation: GenerationId,
    ) -> Result<Self, ApplicationError> {
        check_size(source.len())?;
        let dto: HistoryOwnerDto = serde_json::from_str(source).map_err(|error| {
            failure(format!(
                "Rust authority HISTORY owner JSON decoding failed: {error}"
            ))
        })?;
        let supported_encoding = match dto.schema_version {
            1 => dto.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V1,
            2 => dto.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V2,
            3 => dto.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V3,
            4 => dto.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V4,
            5 => dto.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V5,
            6 => dto.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V6,
            _ => false,
        };
        if !supported_encoding || dto.owner_kind != OWNER_KIND {
            return Err(failure("Rust authority HISTORY owner schema mismatch"));
        }
        let generation_id = GenerationId::parse(&dto.generation_id).map_err(|error| {
            failure(format!(
                "Rust authority HISTORY owner generation is invalid: {error}"
            ))
        })?;
        if generation_id != expected_generation {
            return Err(failure(format!(
                "Rust authority HISTORY owner generation mismatch: expected {expected_generation}, actual {generation_id}"
            )));
        }
        require_hash(&dto.live_runtime_payload_hash, "liveRuntimePayloadHash")?;
        require_hash(&dto.owner_hash, "ownerHash")?;
        if sha256_hex(dto.live_runtime_payload.as_bytes()) != dto.live_runtime_payload_hash {
            return Err(failure("live-runtime payload hash mismatch"));
        }
        let live_runtime = decode_live_cash_stock_snapshot(&dto.live_runtime_payload)
            .map_err(|error| failure(format!("live runtime decoding failed: {error}")))?;
        if live_runtime.generation_id() != generation_id {
            return Err(failure(
                "live-runtime payload generation differs from HISTORY provenance",
            ));
        }
        if encode_live_cash_stock_snapshot(&live_runtime).map_err(|error| {
            failure(format!(
                "live runtime canonical re-encoding failed: {error}"
            ))
        })? != dto.live_runtime_payload
        {
            return Err(failure("live-runtime payload is not exact canonical JSON"));
        }
        let product_catalog = match (
            dto.product_catalog_payload.as_ref(),
            dto.product_catalog_payload_hash.as_ref(),
        ) {
            (None, None) => {
                if dto.schema_version >= SCHEMA_VERSION_V2 && dto.schema_version < SCHEMA_VERSION_V6
                {
                    return Err(failure(
                        "v2/v3 HISTORY owner must contain a product catalog",
                    ));
                }
                None
            }
            (Some(payload), Some(hash)) => {
                if dto.schema_version < SCHEMA_VERSION_V2 {
                    return Err(failure("v1 HISTORY owner cannot contain a product catalog"));
                }
                require_hash(hash, "productCatalogPayloadHash")?;
                if sha256_hex(payload.as_bytes()) != hash.as_str() {
                    return Err(failure("product catalog payload hash mismatch"));
                }
                let catalog = decode_product_catalog(payload).map_err(|error| {
                    failure(format!("product catalog decoding failed: {error}"))
                })?;
                if encode_product_catalog(catalog.catalog()).map_err(|error| {
                    failure(format!("product catalog re-encoding failed: {error}"))
                })? != *payload
                {
                    return Err(failure(
                        "product catalog payload is not exact canonical JSON",
                    ));
                }
                Some(catalog)
            }
            _ => {
                return Err(failure(
                    "product catalog payload and hash must both be present or absent",
                ));
            }
        };
        let product_quotes = match (
            dto.product_quote_payload.as_ref(),
            dto.product_quote_payload_hash.as_ref(),
        ) {
            (None, None) => {
                if dto.schema_version >= SCHEMA_VERSION_V3 && dto.schema_version < SCHEMA_VERSION_V6
                {
                    return Err(failure("v3 HISTORY owner must contain product quotes"));
                }
                None
            }
            (Some(payload), Some(hash)) => {
                if dto.schema_version < SCHEMA_VERSION_V3 || product_catalog.is_none() {
                    return Err(failure(
                        "product quotes require a v3 HISTORY owner with a product catalog",
                    ));
                }
                require_hash(hash, "productQuotePayloadHash")?;
                if sha256_hex(payload.as_bytes()) != hash.as_str() {
                    return Err(failure("product quote payload hash mismatch"));
                }
                let quotes = decode_commodity_quotes(payload).map_err(|error| {
                    failure(format!("product quote snapshot decoding failed: {error}"))
                })?;
                if encode_commodity_quotes(&quotes).map_err(|error| {
                    failure(format!(
                        "product quote snapshot re-encoding failed: {error}"
                    ))
                })? != *payload
                {
                    return Err(failure("product quote payload is not exact canonical JSON"));
                }
                Some(quotes)
            }
            _ => {
                return Err(failure(
                    "product quote payload and hash must both be present or absent",
                ));
            }
        };
        let fund_book = match (
            dto.fund_book_payload.as_ref(),
            dto.fund_book_payload_hash.as_ref(),
        ) {
            (None, None) => {
                if dto.schema_version == SCHEMA_VERSION_V4 {
                    return Err(failure("v4 HISTORY owner must contain a fund book"));
                }
                None
            }
            (Some(payload), Some(hash)) => {
                if dto.schema_version < SCHEMA_VERSION_V4 {
                    return Err(failure("fund book requires a v4 HISTORY owner"));
                }
                require_hash(hash, "fundBookPayloadHash")?;
                if sha256_hex(payload.as_bytes()) != hash.as_str() {
                    return Err(failure("fund book payload hash mismatch"));
                }
                let book = decode_fund_book(payload)
                    .map_err(|error| failure(format!("fund book decoding failed: {error}")))?;
                if encode_fund_book(&book)
                    .map_err(|error| failure(format!("fund book re-encoding failed: {error}")))?
                    != *payload
                {
                    return Err(failure("fund book payload is not exact canonical JSON"));
                }
                Some(book)
            }
            _ => {
                return Err(failure(
                    "fund book payload and hash must both be present or absent",
                ));
            }
        };
        let fund_runtime = match (
            dto.fund_runtime_payload.as_ref(),
            dto.fund_runtime_payload_hash.as_ref(),
        ) {
            (None, None) => {
                if dto.schema_version == SCHEMA_VERSION_V5 {
                    return Err(failure("v5 HISTORY owner must contain a fund runtime"));
                }
                None
            }
            (Some(payload), Some(hash)) => {
                let book = fund_book
                    .as_ref()
                    .ok_or_else(|| failure("fund runtime requires a fund book"))?;
                if dto.schema_version < SCHEMA_VERSION_V5 {
                    return Err(failure("fund runtime requires a v5 HISTORY owner"));
                }
                require_hash(hash, "fundRuntimePayloadHash")?;
                if sha256_hex(payload.as_bytes()) != hash.as_str() {
                    return Err(failure("fund runtime payload hash mismatch"));
                }
                let runtime = decode_fund_runtime_snapshot(payload)
                    .map_err(|error| failure(format!("fund runtime decoding failed: {error}")))?;
                if runtime.book() != book {
                    return Err(failure(
                        "fund runtime embedded book differs from the HISTORY fund book",
                    ));
                }
                if encode_fund_runtime_snapshot(&runtime)
                    .map_err(|error| failure(format!("fund runtime re-encoding failed: {error}")))?
                    != *payload
                {
                    return Err(failure("fund runtime payload is not exact canonical JSON"));
                }
                Some(runtime)
            }
            _ => {
                return Err(failure(
                    "fund runtime payload and hash must both be present or absent",
                ));
            }
        };
        let dividend_runtime = match (
            dto.dividend_runtime_payload.as_ref(),
            dto.dividend_runtime_payload_hash.as_ref(),
        ) {
            (None, None) => {
                if dto.schema_version >= SCHEMA_VERSION_V6 {
                    return Err(failure("v6 HISTORY owner must contain a dividend runtime"));
                }
                None
            }
            (Some(payload), Some(hash)) => {
                if dto.schema_version < SCHEMA_VERSION_V6 {
                    return Err(failure("dividend runtime requires a v6 HISTORY owner"));
                }
                require_hash(hash, "dividendRuntimePayloadHash")?;
                if sha256_hex(payload.as_bytes()) != hash.as_str() {
                    return Err(failure("dividend runtime payload hash mismatch"));
                }
                let runtime = decode_dividend_runtime_snapshot(payload).map_err(|error| {
                    failure(format!("dividend runtime decoding failed: {error}"))
                })?;
                let canonical = encode_dividend_runtime_snapshot(&runtime).map_err(|error| {
                    failure(format!("dividend runtime re-encoding failed: {error}"))
                })?;
                let legacy_v1_payload = payload.starts_with("{\"schemaVersion\":1,");
                if canonical != *payload && !legacy_v1_payload {
                    return Err(failure(
                        "dividend runtime payload is not exact canonical JSON",
                    ));
                }
                Some(runtime)
            }
            _ => {
                return Err(failure(
                    "dividend runtime payload and hash must both be present or absent",
                ));
            }
        };
        let (legacy_history, legacy_history_payload, legacy_history_payload_hash) =
            match (dto.legacy_history_payload, dto.legacy_history_payload_hash) {
                (None, None) => (None, None, None),
                (Some(payload), Some(hash)) => {
                    require_hash(&hash, "legacyHistoryPayloadHash")?;
                    if sha256_hex(payload.as_bytes()) != hash.as_str() {
                        return Err(failure("legacy HISTORY payload hash mismatch"));
                    }
                    let value = decode_legacy_history_part_only(&payload)?;
                    if value.source() != payload {
                        return Err(failure(
                            "legacy HISTORY payload is not exact canonical JSON",
                        ));
                    }
                    (Some(value), Some(payload), Some(hash))
                }
                _ => {
                    return Err(failure(
                        "legacy HISTORY payload and hash must both be present or absent",
                    ));
                }
            };
        let value = Self {
            schema_version: dto.schema_version,
            canonical_encoding_version: dto.canonical_encoding_version,
            generation_id,
            live_runtime,
            live_runtime_payload: dto.live_runtime_payload,
            live_runtime_payload_hash: dto.live_runtime_payload_hash,
            product_catalog,
            product_catalog_payload: dto.product_catalog_payload,
            product_catalog_payload_hash: dto.product_catalog_payload_hash,
            product_quotes,
            product_quote_payload: dto.product_quote_payload,
            product_quote_payload_hash: dto.product_quote_payload_hash,
            fund_book,
            fund_book_payload: dto.fund_book_payload,
            fund_book_payload_hash: dto.fund_book_payload_hash,
            fund_runtime,
            fund_runtime_payload: dto.fund_runtime_payload,
            fund_runtime_payload_hash: dto.fund_runtime_payload_hash,
            dividend_runtime,
            dividend_runtime_payload: dto.dividend_runtime_payload,
            dividend_runtime_payload_hash: dto.dividend_runtime_payload_hash,
            legacy_history,
            legacy_history_payload,
            legacy_history_payload_hash,
            owner_hash: dto.owner_hash,
        };
        if value.compute_owner_hash()? != value.owner_hash {
            return Err(failure("Rust authority HISTORY owner hash mismatch"));
        }
        if value.encode()? != source {
            return Err(failure(
                "Rust authority HISTORY owner is not exact canonical JSON",
            ));
        }
        Ok(value)
    }

    /// 解码一个精确规范 HISTORY owner 使用代结转由其 envelope。
    pub fn decode_standalone(source: &str) -> Result<Self, ApplicationError> {
        #[derive(Deserialize)]
        struct GenerationProbe {
            generation_id: String,
        }

        let probe: GenerationProbe = serde_json::from_str(source).map_err(|error| {
            failure(format!(
                "Rust authority HISTORY owner generation probe failed: {error}"
            ))
        })?;
        let generation_id = GenerationId::parse(&probe.generation_id).map_err(|error| {
            failure(format!(
                "Rust authority HISTORY owner generation is invalid: {error}"
            ))
        })?;
        Self::decode(source, generation_id)
    }

    /// 编码精确规范 HISTORY owner 载荷。
    pub fn encode(&self) -> Result<String, ApplicationError> {
        let encoded = serde_json::to_string(&HistoryOwnerDto {
            schema_version: self.schema_version,
            canonical_encoding_version: self.canonical_encoding_version,
            generation_id: self.generation_id.to_string(),
            owner_kind: OWNER_KIND.to_owned(),
            live_runtime_payload: self.live_runtime_payload.clone(),
            live_runtime_payload_hash: self.live_runtime_payload_hash.clone(),
            live_runtime_state_hash: self.live_runtime.state_hash().to_owned(),
            product_catalog_payload: self.product_catalog_payload.clone(),
            product_catalog_payload_hash: self.product_catalog_payload_hash.clone(),
            product_quote_payload: self.product_quote_payload.clone(),
            product_quote_payload_hash: self.product_quote_payload_hash.clone(),
            fund_book_payload: self.fund_book_payload.clone(),
            fund_book_payload_hash: self.fund_book_payload_hash.clone(),
            fund_runtime_payload: self.fund_runtime_payload.clone(),
            fund_runtime_payload_hash: self.fund_runtime_payload_hash.clone(),
            dividend_runtime_payload: self.dividend_runtime_payload.clone(),
            dividend_runtime_payload_hash: self.dividend_runtime_payload_hash.clone(),
            legacy_history_payload: self.legacy_history_payload.clone(),
            legacy_history_payload_hash: self.legacy_history_payload_hash.clone(),
            owner_hash: self.owner_hash.clone(),
        })
        .map_err(|error| {
            failure(format!(
                "Rust authority HISTORY owner JSON encoding failed: {error}"
            ))
        })?;
        check_size(encoded.len())?;
        Ok(encoded)
    }

    /// 返回 provenance 代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回 HISTORY owner 的 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回完整 live 运行时值。
    #[must_use]
    pub const fn live_runtime(&self) -> &LiveCashStockSnapshotV1 {
        &self.live_runtime
    }

    /// 返回精确 live-runtime 规范载荷。
    #[must_use]
    pub fn live_runtime_payload(&self) -> &str {
        &self.live_runtime_payload
    }

    /// 返回 live-runtime 载荷哈希。
    #[must_use]
    pub fn live_runtime_payload_hash(&self) -> &str {
        &self.live_runtime_payload_hash
    }

    /// 返回可选产品目录快照。
    #[must_use]
    pub fn product_catalog(&self) -> Option<&ProductCatalogSnapshotV1> {
        self.product_catalog.as_ref()
    }

    /// 返回可选产品目录规范载荷。
    #[must_use]
    pub fn product_catalog_payload(&self) -> Option<&str> {
        self.product_catalog_payload.as_deref()
    }

    /// 返回可选产品目录载荷哈希。
    #[must_use]
    pub fn product_catalog_payload_hash(&self) -> Option<&str> {
        self.product_catalog_payload_hash.as_deref()
    }

    /// 返回可选商品报价快照。
    #[must_use]
    pub fn product_quotes(&self) -> Option<&CommodityQuoteSnapshotV1> {
        self.product_quotes.as_ref()
    }

    /// 返回可选商品报价规范载荷。
    #[must_use]
    pub fn product_quote_payload(&self) -> Option<&str> {
        self.product_quote_payload.as_deref()
    }

    /// 返回可选商品报价载荷哈希。
    #[must_use]
    pub fn product_quote_payload_hash(&self) -> Option<&str> {
        self.product_quote_payload_hash.as_deref()
    }

    /// 返回可选基金状态书。
    #[must_use]
    pub fn fund_book(&self) -> Option<&FundBookV1> {
        self.fund_book.as_ref()
    }

    /// 返回可选基金状态书规范载荷。
    #[must_use]
    pub fn fund_book_payload(&self) -> Option<&str> {
        self.fund_book_payload.as_deref()
    }

    /// 返回可选基金状态书载荷哈希。
    #[must_use]
    pub fn fund_book_payload_hash(&self) -> Option<&str> {
        self.fund_book_payload_hash.as_deref()
    }

    /// 返回可选基金运行时 owner。
    #[must_use]
    pub fn fund_runtime(&self) -> Option<&FundRuntimeOwnerV1> {
        self.fund_runtime.as_ref()
    }

    /// 返回可选基金运行时规范载荷。
    #[must_use]
    pub fn fund_runtime_payload(&self) -> Option<&str> {
        self.fund_runtime_payload.as_deref()
    }

    /// 返回可选基金运行时载荷哈希。
    #[must_use]
    pub fn fund_runtime_payload_hash(&self) -> Option<&str> {
        self.fund_runtime_payload_hash.as_deref()
    }

    /// 返回可选 NPC 分红运行时 owner。
    #[must_use]
    pub fn dividend_runtime(&self) -> Option<&DividendRuntimeOwnerV1> {
        self.dividend_runtime.as_ref()
    }

    /// 返回可选 NPC 分红运行时规范载荷。
    #[must_use]
    pub fn dividend_runtime_payload(&self) -> Option<&str> {
        self.dividend_runtime_payload.as_deref()
    }

    /// 返回可选 NPC 分红运行时载荷哈希。
    #[must_use]
    pub fn dividend_runtime_payload_hash(&self) -> Option<&str> {
        self.dividend_runtime_payload_hash.as_deref()
    }

    /// 返回可选旧版 HISTORY 证据。
    #[must_use]
    pub fn legacy_history(&self) -> Option<&LegacyHistoryPartV1> {
        self.legacy_history.as_ref()
    }

    /// 返回可选旧版 HISTORY 规范载荷。
    #[must_use]
    pub fn legacy_history_payload(&self) -> Option<&str> {
        self.legacy_history_payload.as_deref()
    }

    /// 返回可选旧版 HISTORY 载荷哈希。
    #[must_use]
    pub fn legacy_history_payload_hash(&self) -> Option<&str> {
        self.legacy_history_payload_hash.as_deref()
    }

    /// 返回绑定到代 owner 哈希。
    #[must_use]
    pub fn owner_hash(&self) -> &str {
        &self.owner_hash
    }

    fn compute_owner_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = CanonicalWriter::new(OWNER_HASH_DOMAIN).map_err(canonical_error)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .and_then(|()| {
                writer.unsigned_int("canonicalEncodingVersion", self.canonical_encoding_version)
            })
            .map_err(canonical_error)?;
        text(&mut writer, OWNER_KIND)?;
        text(&mut writer, &self.generation_id.to_string())?;
        writer
            .hash_reference("liveRuntimePayloadHash", &self.live_runtime_payload_hash)
            .map_err(canonical_error)?;
        text(&mut writer, "liveRuntimeStateHash")?;
        text(&mut writer, self.live_runtime.state_hash())?;
        if self.schema_version >= SCHEMA_VERSION_V2 {
            match (
                &self.product_catalog_payload,
                &self.product_catalog_payload_hash,
            ) {
                (None, None) => text(&mut writer, "productCatalog:none")?,
                (Some(_), Some(hash)) => {
                    text(&mut writer, "productCatalog:present")?;
                    writer
                        .hash_reference("productCatalogPayloadHash", hash)
                        .map_err(canonical_error)?;
                }
                _ => {
                    return Err(failure("product catalog value and payload hash disagree"));
                }
            }
        }
        if self.schema_version >= SCHEMA_VERSION_V3 {
            match (
                &self.product_quote_payload,
                &self.product_quote_payload_hash,
            ) {
                (None, None) => text(&mut writer, "productQuotes:none")?,
                (Some(_), Some(hash)) => {
                    text(&mut writer, "productQuotes:present")?;
                    writer
                        .hash_reference("productQuotePayloadHash", hash)
                        .map_err(canonical_error)?;
                }
                _ => {
                    return Err(failure("product quote value and payload hash disagree"));
                }
            }
        }
        if self.schema_version >= SCHEMA_VERSION_V4 {
            match (&self.fund_book_payload, &self.fund_book_payload_hash) {
                (None, None) => text(&mut writer, "fundBook:none")?,
                (Some(_), Some(hash)) => {
                    text(&mut writer, "fundBook:present")?;
                    writer
                        .hash_reference("fundBookPayloadHash", hash)
                        .map_err(canonical_error)?;
                }
                _ => {
                    return Err(failure("fund book value and payload hash disagree"));
                }
            }
        }
        if self.schema_version >= SCHEMA_VERSION_V5 {
            match (&self.fund_runtime_payload, &self.fund_runtime_payload_hash) {
                (None, None) => text(&mut writer, "fundRuntime:none")?,
                (Some(_), Some(hash)) => {
                    text(&mut writer, "fundRuntime:present")?;
                    writer
                        .hash_reference("fundRuntimePayloadHash", hash)
                        .map_err(canonical_error)?;
                }
                _ => {
                    return Err(failure("fund runtime value and payload hash disagree"));
                }
            }
        }
        if self.schema_version >= SCHEMA_VERSION_V6 {
            match (
                &self.dividend_runtime_payload,
                &self.dividend_runtime_payload_hash,
            ) {
                (None, None) => text(&mut writer, "dividendRuntime:none")?,
                (Some(_), Some(hash)) => {
                    text(&mut writer, "dividendRuntime:present")?;
                    writer
                        .hash_reference("dividendRuntimePayloadHash", hash)
                        .map_err(canonical_error)?;
                }
                _ => {
                    return Err(failure("dividend runtime value and payload hash disagree"));
                }
            }
        }
        match (
            &self.legacy_history_payload,
            &self.legacy_history_payload_hash,
        ) {
            (None, None) => text(&mut writer, "legacyHistory:none")?,
            (Some(_), Some(hash)) => {
                text(&mut writer, "legacyHistory:present")?;
                writer
                    .hash_reference("legacyHistoryPayloadHash", hash)
                    .map_err(canonical_error)?;
            }
            _ => {
                return Err(failure("legacy HISTORY value and payload hash disagree"));
            }
        }
        Ok(writer.finish_hex())
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct HistoryOwnerDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    owner_kind: String,
    live_runtime_payload: String,
    live_runtime_payload_hash: String,
    live_runtime_state_hash: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    product_catalog_payload: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    product_catalog_payload_hash: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    product_quote_payload: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    product_quote_payload_hash: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    fund_book_payload: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    fund_book_payload_hash: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    fund_runtime_payload: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    fund_runtime_payload_hash: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    dividend_runtime_payload: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    dividend_runtime_payload_hash: Option<String>,
    legacy_history_payload: Option<String>,
    legacy_history_payload_hash: Option<String>,
    owner_hash: String,
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ApplicationError> {
    writer.text(value).map_err(canonical_error)
}

fn canonical_error(error: sxb_canonical::CanonicalError) -> ApplicationError {
    failure(format!(
        "Rust authority HISTORY owner canonical encoding failed: {error}"
    ))
}

fn require_hash(value: &str, label: &str) -> Result<(), ApplicationError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be 64 lower-case hexadecimal characters"
        )));
    }
    Ok(())
}

fn check_size(length: usize) -> Result<(), ApplicationError> {
    if length > MAX_CANONICAL_BYTES {
        return Err(failure(format!(
            "Rust authority HISTORY owner exceeds the {MAX_CANONICAL_BYTES}-byte limit"
        )));
    }
    Ok(())
}

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut result = String::with_capacity(64);
    for value in digest {
        result.push(char::from_digit(u32::from(value >> 4), 16).unwrap_or('0'));
        result.push(char::from_digit(u32::from(value & 0x0f), 16).unwrap_or('0'));
    }
    result
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_canonical::CanonicalWriter;
    use sxb_corporate::{
        decode_dividend_runtime_snapshot, encode_dividend_runtime_snapshot,
        DividendMonthlyReportClaimLineV1, DividendRuntimeOwnerV1,
    };

    fn live_snapshot() -> Result<LiveCashStockSnapshotV1, Box<dyn std::error::Error>> {
        Ok(crate::live_market_session_tests::bootstrap(2)?
            .runtime
            .capture_snapshot()?)
    }

    #[test]
    fn standalone_dividend_runtime_round_trips_without_optional_products(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let live = live_snapshot()?;
        let generation = live.generation_id();
        let mut dividend = DividendRuntimeOwnerV1::new("history-dividend-only".to_owned())?;
        dividend.advance_to(1)?;
        dividend.claim_monthly_report_period(
            "acct-alpha",
            30,
            true,
            "monthly-dividend-value-yield-v1",
            &[DividendMonthlyReportClaimLineV1::new(
                "equity:aaa".to_owned(),
                100,
                100_000,
                10_000,
                false,
            )?],
        )?;
        let owner = RustAuthorityHistoryOwnerV1::new_with_dividend_runtime(
            generation,
            live,
            dividend.clone(),
            None,
        )?;
        assert_eq!(owner.schema_version(), SCHEMA_VERSION_V6);
        assert!(owner.product_catalog().is_none());
        assert!(owner.product_quotes().is_none());
        assert!(owner.fund_runtime().is_none());
        assert_eq!(owner.dividend_runtime(), Some(&dividend));
        let encoded = owner.encode()?;
        let decoded = RustAuthorityHistoryOwnerV1::decode(&encoded, generation)?;
        assert_eq!(decoded, owner);
        let standalone = RustAuthorityHistoryOwnerV1::decode_standalone(&encoded)?;
        assert_eq!(standalone, owner);
        Ok(())
    }

    #[test]
    fn history_v6_migrates_canonical_v1_dividend_child_without_mutating_source(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let live = live_snapshot()?;
        let generation = live.generation_id();
        let mut dividend = DividendRuntimeOwnerV1::new("legacy-history-dividends".to_owned())?;
        dividend.advance_to(1)?;
        let mut owner = RustAuthorityHistoryOwnerV1::new_with_dividend_runtime(
            generation, live, dividend, None,
        )?;

        let mut legacy_writer = CanonicalWriter::new("SXB_DIVIDEND_RUNTIME_V1")?;
        legacy_writer.unsigned_int("schemaVersion", 1)?;
        legacy_writer.text("legacy-history-dividends")?;
        legacy_writer.optional_signed_long("serviceDay", Some(1))?;
        legacy_writer.optional_signed_long("lastRecordDay", None)?;
        legacy_writer.optional_signed_long("lastPaymentDay", None)?;
        let legacy_state_hash = legacy_writer.finish_hex();
        let legacy_payload = format!(
            concat!(
                "{{\"schemaVersion\":1,\"runtimeId\":\"legacy-history-dividends\",",
                "\"serviceDay\":1,\"lastRecordDay\":null,\"lastPaymentDay\":null,",
                "\"actions\":[],\"claims\":[],\"recordReceipts\":[],\"paymentReceipts\":[],",
                "\"stateHash\":\"{}\"}}"
            ),
            legacy_state_hash
        );
        let migrated = decode_dividend_runtime_snapshot(&legacy_payload)?;
        owner.dividend_runtime = Some(migrated.clone());
        owner.dividend_runtime_payload = Some(legacy_payload.clone());
        owner.dividend_runtime_payload_hash = Some(sha256_hex(legacy_payload.as_bytes()));
        owner.owner_hash = owner.compute_owner_hash()?;
        assert_ne!(encode_dividend_runtime_snapshot(&migrated)?, legacy_payload);

        let encoded = owner.encode()?;
        let decoded = RustAuthorityHistoryOwnerV1::decode(&encoded, generation)?;
        assert_eq!(decoded.dividend_runtime(), Some(&migrated));
        assert_eq!(
            decoded.dividend_runtime_payload(),
            Some(legacy_payload.as_str())
        );
        Ok(())
    }
}
