//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_company_rekey.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   解码公司目录重键请求，把六域 live snapshot 交给 Rust 重键事务并输出有界响应。
//!
//! 边界与不变量：
//!   只处理 ABI39 传入的 JSON 与重键映射，不读取游戏对象或物理存档；失败必须显式返回错误状态，
//!   不得伪造重键历史或放宽未知字段校验。
//!
//! 已知风险：
//!   真实 Campaign 迁移/读档与物理 I/O 仍需玩家主动实机验证。
//!
//! 最近修改：2026-12-17 00:00:00 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::panic::{catch_unwind, AssertUnwindSafe};
use sxb_application::{
    decode_live_cash_stock_snapshot, CompanyCatalogRustRekeyV1, LiveCashStockSnapshotV1,
    RustAuthorityHistoryOwnerV1,
};
use sxb_corporate::decode_dividend_runtime_snapshot;
use sxb_funds::{decode_fund_book, decode_fund_runtime_snapshot, FundRuntimeOwnerV1};
use sxb_products::{
    decode_commodity_quotes, decode_product_catalog, CommodityQuoteSnapshotV1,
    ProductCatalogSnapshotV1,
};

const SCHEMA_VERSION: u32 = 1;
const DIAGNOSTIC_CODE: &str = "SXB-LIVE-COMPANY-REKEY";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyCatalogHistoryRekeyRequestV1 {
    schema_version: u32,
    live_runtime_json: String,
    #[serde(default)]
    product_catalog_json: Option<String>,
    #[serde(default)]
    product_quote_json: Option<String>,
    #[serde(default)]
    fund_book_json: Option<String>,
    #[serde(default)]
    fund_runtime_json: Option<String>,
    #[serde(default)]
    dividend_runtime_json: Option<String>,
    mapping: CompanyCatalogRustRekeyV1,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyCatalogHistoryRekeyResponseV1 {
    schema_version: u32,
    status: &'static str,
    history_encoding_version: u32,
    live_runtime_json: String,
    live_runtime_state_hash: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    product_catalog_json: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    product_catalog_state_hash: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    product_quote_json: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    fund_book_json: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    fund_runtime_json: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    dividend_runtime_json: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    dividend_runtime_state_hash: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyCatalogHistoryRekeyErrorV1 {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: &'static str,
    diagnostic: String,
}

pub(crate) fn rekey_company_catalog_history(source: &str) -> String {
    match catch_unwind(AssertUnwindSafe(|| rekey_inner(source))) {
        Ok(Ok(response)) => serde_json::to_string(&response)
            .unwrap_or_else(|_| error_json("response serialization failed")),
        Ok(Err(diagnostic)) => error_json(&diagnostic),
        Err(_) => {
            let error = CompanyCatalogHistoryRekeyErrorV1 {
                schema_version: SCHEMA_VERSION,
                status: "ERROR",
                diagnostic_code: "SXB-LIVE-COMPANY-REKEY-PANIC",
                diagnostic: "company catalog HISTORY rekey panicked".to_owned(),
            };
            serde_json::to_string(&error).unwrap_or_else(|_| {
                "{\"schemaVersion\":1,\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-COMPANY-REKEY-PANIC\",\"diagnostic\":\"serialization failed\"}".to_owned()
            })
        }
    }
}

fn rekey_inner(source: &str) -> Result<CompanyCatalogHistoryRekeyResponseV1, String> {
    let request: CompanyCatalogHistoryRekeyRequestV1 = serde_json::from_str(source)
        .map_err(|error| format!("request JSON is invalid: {error}"))?;
    if request.schema_version != SCHEMA_VERSION {
        return Err(format!(
            "unsupported company catalog HISTORY rekey schema version: {}",
            request.schema_version
        ));
    }
    let live_runtime = decode_live_cash_stock_snapshot(&request.live_runtime_json)
        .map_err(|error| format!("live runtime payload is invalid: {error}"))?;
    let generation_id = live_runtime.generation_id();
    let product_catalog = decode_optional(
        request.product_catalog_json.as_deref(),
        "product catalog",
        decode_product_catalog,
    )?;
    let product_quotes = decode_optional(
        request.product_quote_json.as_deref(),
        "product quote snapshot",
        decode_commodity_quotes,
    )?;
    let fund_book = decode_optional(
        request.fund_book_json.as_deref(),
        "fund book",
        decode_fund_book,
    )?;
    let fund_runtime = decode_optional(
        request.fund_runtime_json.as_deref(),
        "fund runtime",
        decode_fund_runtime_snapshot,
    )?;
    let dividend_runtime = decode_optional(
        request.dividend_runtime_json.as_deref(),
        "dividend runtime",
        decode_dividend_runtime_snapshot,
    )?;
    let owner = build_owner(
        generation_id,
        live_runtime,
        product_catalog,
        product_quotes,
        fund_book,
        fund_runtime,
        dividend_runtime,
    )?;
    let rekeyed = owner
        .rekey_company_catalog(&request.mapping)
        .map_err(|error| format!("company catalog HISTORY rekey failed: {error}"))?;
    let encoded = rekeyed
        .encode()
        .map_err(|error| format!("rekeyed HISTORY owner encoding failed: {error}"))?;
    let verified = RustAuthorityHistoryOwnerV1::decode_standalone(&encoded)
        .map_err(|error| format!("rekeyed HISTORY owner strict readback failed: {error}"))?;
    if verified != rekeyed {
        return Err("rekeyed HISTORY owner readback differs from candidate".to_owned());
    }
    Ok(CompanyCatalogHistoryRekeyResponseV1 {
        schema_version: SCHEMA_VERSION,
        status: "REKEYED",
        history_encoding_version: verified.schema_version(),
        live_runtime_json: verified.live_runtime_payload().to_owned(),
        live_runtime_state_hash: verified.live_runtime().state_hash().to_owned(),
        product_catalog_json: verified.product_catalog_payload().map(str::to_owned),
        product_catalog_state_hash: verified
            .product_catalog()
            .map(|catalog| catalog.state_hash().to_owned()),
        product_quote_json: verified.product_quote_payload().map(str::to_owned),
        fund_book_json: verified.fund_book_payload().map(str::to_owned),
        fund_runtime_json: verified.fund_runtime_payload().map(str::to_owned),
        dividend_runtime_json: verified.dividend_runtime_payload().map(str::to_owned),
        dividend_runtime_state_hash: verified
            .dividend_runtime()
            .map(|runtime| runtime.state_hash().to_owned()),
    })
}

fn decode_optional<T, E>(
    source: Option<&str>,
    label: &str,
    decode: impl FnOnce(&str) -> Result<T, E>,
) -> Result<Option<T>, String>
where
    E: std::fmt::Display,
{
    source
        .map(|value| decode(value).map_err(|error| format!("{label} payload is invalid: {error}")))
        .transpose()
}

#[allow(clippy::too_many_arguments)]
fn build_owner(
    generation_id: sxb_types::GenerationId,
    live_runtime: LiveCashStockSnapshotV1,
    product_catalog: Option<ProductCatalogSnapshotV1>,
    product_quotes: Option<CommodityQuoteSnapshotV1>,
    fund_book: Option<sxb_funds::FundBookV1>,
    fund_runtime: Option<FundRuntimeOwnerV1>,
    dividend_runtime: Option<sxb_corporate::DividendRuntimeOwnerV1>,
) -> Result<RustAuthorityHistoryOwnerV1, String> {
    let owner = match (
        product_catalog,
        product_quotes,
        fund_book,
        fund_runtime,
        dividend_runtime,
    ) {
        (None, None, None, None, None) => {
            RustAuthorityHistoryOwnerV1::new(generation_id, live_runtime, None)
        }
        (Some(catalog), None, None, None, None) => {
            RustAuthorityHistoryOwnerV1::new_with_product_catalog(
                generation_id,
                live_runtime,
                catalog,
                None,
            )
        }
        (Some(catalog), Some(quotes), None, None, None) => {
            RustAuthorityHistoryOwnerV1::new_with_product_state(
                generation_id,
                live_runtime,
                catalog,
                quotes,
                None,
            )
        }
        (Some(catalog), Some(quotes), Some(book), None, None) => {
            RustAuthorityHistoryOwnerV1::new_with_fund_book(
                generation_id,
                live_runtime,
                catalog,
                quotes,
                book,
                None,
            )
        }
        (Some(catalog), Some(quotes), Some(book), Some(runtime), None) => {
            RustAuthorityHistoryOwnerV1::new_with_fund_runtime(
                generation_id,
                live_runtime,
                catalog,
                quotes,
                book,
                runtime,
                None,
            )
        }
        (Some(catalog), Some(quotes), None, Some(runtime), None) => {
            let book = runtime.book().clone();
            RustAuthorityHistoryOwnerV1::new_with_fund_runtime(
                generation_id,
                live_runtime,
                catalog,
                quotes,
                book,
                runtime,
                None,
            )
        }
        (Some(catalog), Some(quotes), None, None, Some(dividend)) => {
            RustAuthorityHistoryOwnerV1::new_with_fund_runtime_and_dividend_runtime(
                generation_id,
                live_runtime,
                catalog,
                quotes,
                None,
                None,
                dividend,
                None,
            )
        }
        (Some(catalog), Some(quotes), Some(book), Some(runtime), Some(dividend)) => {
            RustAuthorityHistoryOwnerV1::new_with_fund_runtime_and_dividend_runtime(
                generation_id,
                live_runtime,
                catalog,
                quotes,
                Some(book),
                Some(runtime),
                dividend,
                None,
            )
        }
        (Some(catalog), Some(quotes), None, Some(runtime), Some(dividend)) => {
            let book = runtime.book().clone();
            RustAuthorityHistoryOwnerV1::new_with_fund_runtime_and_dividend_runtime(
                generation_id,
                live_runtime,
                catalog,
                quotes,
                Some(book),
                Some(runtime),
                dividend,
                None,
            )
        }
        _ => {
            return Err(
                "HISTORY payload combination is not supported by RustLiveHistoryPartCodec"
                    .to_owned(),
            );
        }
    };
    owner.map_err(|error| format!("HISTORY payload closure is invalid: {error}"))
}

fn error_json(diagnostic: &str) -> String {
    serde_json::to_string(&CompanyCatalogHistoryRekeyErrorV1 {
        schema_version: SCHEMA_VERSION,
        status: "ERROR",
        diagnostic_code: DIAGNOSTIC_CODE,
        diagnostic: diagnostic.to_owned(),
    })
    .unwrap_or_else(|_| {
        json!({
            "schemaVersion": SCHEMA_VERSION,
            "status": "ERROR",
            "diagnosticCode": DIAGNOSTIC_CODE,
            "diagnostic": "error serialization failed"
        })
        .to_string()
    })
}

#[cfg(test)]
mod tests {
    use super::rekey_company_catalog_history;
    use serde_json::{json, Value};
    use std::collections::BTreeMap;
    use sxb_application::{
        decode_live_cash_stock_snapshot, encode_live_cash_stock_snapshot, CompanyCatalogRustRekeyV1,
    };
    use sxb_corporate::{encode_dividend_runtime_snapshot, DividendRuntimeOwnerV1};
    use sxb_funds::{
        encode_fund_book, encode_fund_runtime_snapshot, FundCalendarPolicyV1, FundDefinitionV1,
        FundFeePolicyV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
    };
    use sxb_products::{
        encode_commodity_quotes, encode_product_catalog, CommodityListingPolicyV1,
        CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1, CommodityRegistryV1,
        ExchangeVenuePolicyV1, ProductCatalogSnapshotV1, ProductCatalogV1,
    };
    use sxb_types::Money;

    const LIVE_SNAPSHOT: &str =
        include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");

    #[test]
    fn rekey_operation_rebuilds_v6_payloads_and_fails_closed_on_missing_mapping(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source_live =
            decode_live_cash_stock_snapshot(LIVE_SNAPSHOT.trim_end_matches(['\r', '\n']))?;
        let canonical_live = encode_live_cash_stock_snapshot(&source_live)?;
        let catalog = ProductCatalogSnapshotV1::new(ProductCatalogV1::new(
            CommodityRegistryV1::new(
                CommodityListingPolicyV1::current_default()?,
                ExchangeVenuePolicyV1::new(
                    "sector-bourse".to_owned(),
                    "core".to_owned(),
                    Vec::new(),
                )?,
            ),
            Vec::new(),
        )?)?;
        let catalog_json = encode_product_catalog(catalog.catalog())?;
        let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
        let quotes_json = encode_commodity_quotes(&quotes)?;
        let mut dividend = DividendRuntimeOwnerV1::new("abi-rekey-dividends".to_owned())?;
        dividend.advance_to(1)?;
        let dividend_json = encode_dividend_runtime_snapshot(&dividend)?;
        let mapping = CompanyCatalogRustRekeyV1 {
            instrument_ids: BTreeMap::from([
                ("equity:aaa".to_owned(), "eq.portable.aaa".to_owned()),
                ("equity:bbb".to_owned(), "equity:bbb".to_owned()),
            ]),
            impact_state_hashes: BTreeMap::from([("b".repeat(64), "1".repeat(64))]),
            participant_open_input_hashes: BTreeMap::from([("e".repeat(64), "2".repeat(64))]),
            ..CompanyCatalogRustRekeyV1::default()
        };
        let request = json!({
            "schemaVersion": 1,
            "liveRuntimeJson": canonical_live,
            "productCatalogJson": catalog_json,
            "productQuoteJson": quotes_json,
            "dividendRuntimeJson": dividend_json,
            "mapping": mapping,
        });
        let response: Value =
            serde_json::from_str(&rekey_company_catalog_history(&request.to_string()))?;
        assert_eq!(response["status"], "REKEYED");
        assert_eq!(response["historyEncodingVersion"], 6);
        let migrated_live: Value = serde_json::from_str(
            response["liveRuntimeJson"]
                .as_str()
                .ok_or("live JSON missing")?,
        )?;
        let migrated_quotes = migrated_live["quotes"]
            .as_array()
            .ok_or("migrated quotes are not an array")?;
        let migrated_quote = migrated_quotes
            .iter()
            .find(|quote| quote["instrument_id"] == "eq.portable.aaa")
            .ok_or("migrated portable quote is missing")?;
        assert!(migrated_quotes
            .iter()
            .all(|quote| quote["instrument_id"] != "equity:aaa"));
        assert_eq!(migrated_quote["market_base_snapshot_hash"], "d".repeat(64));
        assert_eq!(
            migrated_quote["participant_liquidity_input_hash"],
            "f".repeat(64)
        );

        let mut missing = request.clone();
        missing["mapping"]["instrumentIds"] = json!({});
        let error: Value =
            serde_json::from_str(&rekey_company_catalog_history(&missing.to_string()))?;
        assert_eq!(error["status"], "ERROR");
        assert_eq!(error["diagnosticCode"], "SXB-LIVE-COMPANY-REKEY");
        assert!(error["diagnostic"]
            .as_str()
            .is_some_and(|value| value.contains("mapping")));
        Ok(())
    }

    #[test]
    fn rekey_operation_accepts_v5_and_v6_with_fund_book_runtime(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source_live =
            decode_live_cash_stock_snapshot(LIVE_SNAPSHOT.trim_end_matches(['\r', '\n']))?;
        let canonical_live = encode_live_cash_stock_snapshot(&source_live)?;
        let catalog = ProductCatalogSnapshotV1::new(ProductCatalogV1::new(
            CommodityRegistryV1::new(
                CommodityListingPolicyV1::current_default()?,
                ExchangeVenuePolicyV1::new(
                    "sector-bourse".to_owned(),
                    "core".to_owned(),
                    Vec::new(),
                )?,
            ),
            Vec::new(),
        )?)?;
        let catalog_json = encode_product_catalog(catalog.catalog())?;
        let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
        let quotes_json = encode_commodity_quotes(&quotes)?;
        let fee = FundFeePolicyV1::new(0, 0, 0)?;
        let calendar = FundCalendarPolicyV1::stage5_default()?;
        let quota = FundQuotaPolicyV1::new(Money::from_whole_credits(1_000)?, 1_000)?;
        let fund_runtime = FundRuntimeOwnerV1::new(
            "abi-rekey-funds".to_owned(),
            FundDefinitionV1::stage5_composite_index(
                "abi-rekey-index".to_owned(),
                fee,
                calendar,
                quota,
            )?,
            FundDefinitionV1::stage5_money_market(
                "abi-rekey-money-market".to_owned(),
                fee,
                calendar,
                quota,
            )?,
        )?;
        let fund_book_json = encode_fund_book(fund_runtime.book())?;
        let fund_runtime_json = encode_fund_runtime_snapshot(&fund_runtime)?;
        let mut dividend = DividendRuntimeOwnerV1::new("abi-rekey-v6".to_owned())?;
        dividend.advance_to(1)?;
        let dividend_json = encode_dividend_runtime_snapshot(&dividend)?;
        let mapping = CompanyCatalogRustRekeyV1 {
            instrument_ids: BTreeMap::from([
                ("equity:aaa".to_owned(), "eq.portable.aaa".to_owned()),
                ("equity:bbb".to_owned(), "equity:bbb".to_owned()),
            ]),
            impact_state_hashes: BTreeMap::from([("b".repeat(64), "1".repeat(64))]),
            participant_open_input_hashes: BTreeMap::from([("e".repeat(64), "2".repeat(64))]),
            ..CompanyCatalogRustRekeyV1::default()
        };

        for (with_dividend, expected_version) in [(false, 5), (true, 6)] {
            let mut request = json!({
                "schemaVersion": 1,
                "liveRuntimeJson": canonical_live,
                "productCatalogJson": catalog_json,
                "productQuoteJson": quotes_json,
                "fundBookJson": fund_book_json,
                "fundRuntimeJson": fund_runtime_json,
                "mapping": mapping,
            });
            if with_dividend {
                request["dividendRuntimeJson"] = json!(dividend_json);
            }
            let response: Value =
                serde_json::from_str(&rekey_company_catalog_history(&request.to_string()))?;
            assert_eq!(response["status"], "REKEYED");
            assert_eq!(response["historyEncodingVersion"], expected_version);
            assert_eq!(
                response["fundBookJson"].as_str(),
                Some(fund_book_json.as_str())
            );
            assert_eq!(
                response["fundRuntimeJson"].as_str(),
                Some(fund_runtime_json.as_str())
            );
            assert_eq!(
                response.get("dividendRuntimeJson").and_then(Value::as_str),
                with_dividend.then_some(dividend_json.as_str())
            );
        }
        Ok(())
    }
}
