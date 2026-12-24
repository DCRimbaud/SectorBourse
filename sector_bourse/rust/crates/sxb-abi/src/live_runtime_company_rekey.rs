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
#[cfg(test)]
use serde_json::json;
use std::collections::BTreeMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use sxb_application::{
    decode_live_cash_stock_snapshot_binary, encode_live_cash_stock_snapshot_binary,
    CompanyCatalogRustRekeyV1, LiveCashStockSnapshotV1, RustAuthorityHistoryOwnerV1,
};
use sxb_corporate::{
    decode_dividend_runtime_snapshot_binary, encode_dividend_runtime_snapshot_binary,
};
use sxb_funds::{
    decode_fund_book_binary, decode_fund_runtime_snapshot_binary, encode_fund_book_binary,
    encode_fund_runtime_snapshot_binary, FundRuntimeOwnerV1,
};
use sxb_products::{
    decode_commodity_quotes_binary, decode_product_catalog_binary, encode_commodity_quotes_binary,
    encode_product_catalog_binary, CommodityQuoteSnapshotV1, ProductCatalogSnapshotV1,
};

const SCHEMA_VERSION: u32 = 1;
const DIAGNOSTIC_CODE: &str = "SXB-LIVE-COMPANY-REKEY";

fn decode_company_catalog_rust_rekey(
    source: &sxb_protocol::generated::sxb::protocol::SxbCompanyCatalogRuntimeRekeyCompanyCatalogRustRekeyV1T,
) -> Result<CompanyCatalogRustRekeyV1, String> {
    Ok(CompanyCatalogRustRekeyV1 {
        instrument_ids: decode_rekey_map(source.instrument_ids.as_ref(), "instrumentIds")?,
        company_ids: decode_rekey_map(source.company_ids.as_ref(), "companyIds")?,
        impact_state_hashes: decode_rekey_map(
            source.impact_state_hashes.as_ref(),
            "impactStateHashes",
        )?,
        participant_open_input_hashes: decode_rekey_map(
            source.participant_open_input_hashes.as_ref(),
            "participantOpenInputHashes",
        )?,
        position_payload_hashes: decode_rekey_map(
            source.position_payload_hashes.as_ref(),
            "positionPayloadHashes",
        )?,
        termination_plan_ids: decode_rekey_map(
            source.termination_plan_ids.as_ref(),
            "terminationPlanIds",
        )?,
        termination_quote_ids: decode_rekey_map(
            source.termination_quote_ids.as_ref(),
            "terminationQuoteIds",
        )?,
        termination_quote_hashes: decode_rekey_map(
            source.termination_quote_hashes.as_ref(),
            "terminationQuoteHashes",
        )?,
        termination_company_state_hashes: decode_rekey_map(
            source.termination_company_state_hashes.as_ref(),
            "terminationCompanyStateHashes",
        )?,
        termination_market_evidence_hashes: decode_rekey_map(
            source.termination_market_evidence_hashes.as_ref(),
            "terminationMarketEvidenceHashes",
        )?,
        termination_batch_identity_hashes: decode_rekey_map(
            source.termination_batch_identity_hashes.as_ref(),
            "terminationBatchIdentityHashes",
        )?,
    })
}

fn decode_rekey_map(
    entries: Option<&Vec<sxb_protocol::generated::sxb::protocol::SxbMapEntryStringV1T>>,
    label: &str,
) -> Result<BTreeMap<String, String>, String> {
    let entries = entries.ok_or_else(|| format!("missing {label}"))?;
    let mut output = BTreeMap::new();
    for entry in entries {
        let key = entry
            .key
            .clone()
            .ok_or_else(|| format!("missing {label} key"))?;
        let value = entry
            .value
            .clone()
            .ok_or_else(|| format!("missing {label} value"))?;
        if output.insert(key, value).is_some() {
            return Err(format!("duplicate {label} key"));
        }
    }
    Ok(output)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyCatalogHistoryRekeyRequestV1 {
    schema_version: u32,
    live_runtime_snapshot: Vec<u8>,
    #[serde(default)]
    product_catalog_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    product_quote_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    fund_book_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    fund_runtime_snapshot: Option<Vec<u8>>,
    #[serde(default)]
    dividend_runtime_snapshot: Option<Vec<u8>>,
    mapping: CompanyCatalogRustRekeyV1,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyCatalogHistoryRekeyResponseV1 {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    diagnostic: Option<String>,
    history_encoding_version: u32,
    live_runtime_snapshot: Vec<u8>,
    live_runtime_state_hash: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    product_catalog_snapshot: Option<Vec<u8>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    product_catalog_state_hash: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    product_quote_snapshot: Option<Vec<u8>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    fund_book_snapshot: Option<Vec<u8>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    fund_runtime_snapshot: Option<Vec<u8>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    dividend_runtime_snapshot: Option<Vec<u8>>,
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

fn rekey_typed(
    request: CompanyCatalogHistoryRekeyRequestV1,
) -> CompanyCatalogHistoryRekeyResponseV1 {
    catch_unwind(AssertUnwindSafe(|| rekey_inner(request)))
        .unwrap_or_else(|_| rekey_invalid("company catalog HISTORY rekey panicked"))
}

fn rekey_invalid(diagnostic: &str) -> CompanyCatalogHistoryRekeyResponseV1 {
    CompanyCatalogHistoryRekeyResponseV1 {
        schema_version: SCHEMA_VERSION,
        status: "ERROR",
        diagnostic_code: Some(DIAGNOSTIC_CODE),
        diagnostic: Some(diagnostic.to_owned()),
        history_encoding_version: 0,
        live_runtime_snapshot: Vec::new(),
        live_runtime_state_hash: String::new(),
        product_catalog_snapshot: None,
        product_catalog_state_hash: None,
        product_quote_snapshot: None,
        fund_book_snapshot: None,
        fund_runtime_snapshot: None,
        dividend_runtime_snapshot: None,
        dividend_runtime_state_hash: None,
    }
}

fn rekey_inner(
    request: CompanyCatalogHistoryRekeyRequestV1,
) -> CompanyCatalogHistoryRekeyResponseV1 {
    match rekey_domain(request) {
        Ok(response) => response,
        Err(diagnostic) => rekey_invalid(&diagnostic),
    }
}

fn rekey_domain(
    request: CompanyCatalogHistoryRekeyRequestV1,
) -> Result<CompanyCatalogHistoryRekeyResponseV1, String> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(format!(
            "unsupported company catalog HISTORY rekey schema version: {}",
            request.schema_version
        ));
    }
    let live_runtime = decode_live_cash_stock_snapshot_binary(&request.live_runtime_snapshot)
        .map_err(|error| format!("live runtime payload is invalid: {error}"))?;
    let generation_id = live_runtime.generation_id();
    let product_catalog = decode_optional(
        request.product_catalog_snapshot.as_deref(),
        "product catalog",
        decode_product_catalog_binary,
    )?;
    let product_quotes = decode_optional(
        request.product_quote_snapshot.as_deref(),
        "product quote snapshot",
        decode_commodity_quotes_binary,
    )?;
    let fund_book = decode_optional(
        request.fund_book_snapshot.as_deref(),
        "fund book",
        decode_fund_book_binary,
    )?;
    let fund_runtime = decode_optional(
        request.fund_runtime_snapshot.as_deref(),
        "fund runtime",
        decode_fund_runtime_snapshot_binary,
    )?;
    let dividend_runtime = decode_optional(
        request.dividend_runtime_snapshot.as_deref(),
        "dividend runtime",
        decode_dividend_runtime_snapshot_binary,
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
        diagnostic_code: None,
        diagnostic: None,
        history_encoding_version: verified.schema_version(),
        live_runtime_snapshot: encode_live_cash_stock_snapshot_binary(verified.live_runtime())
            .map_err(|error| format!("rekeyed live runtime encoding failed: {error}"))?,
        live_runtime_state_hash: verified.live_runtime().state_hash().to_owned(),
        product_catalog_snapshot: verified
            .product_catalog()
            .map(|snapshot| encode_product_catalog_binary(snapshot.catalog()))
            .transpose()
            .map_err(|error| format!("rekeyed product catalog encoding failed: {error}"))?,
        product_catalog_state_hash: verified
            .product_catalog()
            .map(|catalog| catalog.state_hash().to_owned()),
        product_quote_snapshot: verified
            .product_quotes()
            .map(encode_commodity_quotes_binary)
            .transpose()
            .map_err(|error| format!("rekeyed product quote encoding failed: {error}"))?,
        fund_book_snapshot: verified
            .fund_book()
            .map(encode_fund_book_binary)
            .transpose()
            .map_err(|error| format!("rekeyed fund book encoding failed: {error}"))?,
        fund_runtime_snapshot: verified
            .fund_runtime()
            .map(encode_fund_runtime_snapshot_binary)
            .transpose()
            .map_err(|error| format!("rekeyed fund runtime encoding failed: {error}"))?,
        dividend_runtime_snapshot: verified
            .dividend_runtime()
            .map(encode_dividend_runtime_snapshot_binary)
            .transpose()
            .map_err(|error| format!("rekeyed dividend runtime encoding failed: {error}"))?,
        dividend_runtime_state_hash: verified
            .dividend_runtime()
            .map(|runtime| runtime.state_hash().to_owned()),
    })
}

#[cfg(test)]
pub(crate) fn rekey_company_catalog_history(source: &str) -> String {
    let request: CompanyCatalogHistoryRekeyRequestV1 = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(error) => return error_json(&format!("request JSON is invalid: {error}")),
    };
    serde_json::to_string(&rekey_typed(request))
        .unwrap_or_else(|_| error_json("response serialization failed"))
}

fn decode_optional<T, E>(
    source: Option<&[u8]>,
    label: &str,
    decode: impl FnOnce(&[u8]) -> Result<T, E>,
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
    let fund_book = match (fund_book, fund_runtime.as_ref()) {
        (None, Some(runtime)) => Some(runtime.book().clone()),
        (book, _) => book,
    };
    RustAuthorityHistoryOwnerV1::new_with_side_domains(
        generation_id,
        live_runtime,
        product_catalog,
        product_quotes,
        fund_book,
        fund_runtime,
        dividend_runtime,
        None,
    )
    .map_err(|error| format!("HISTORY payload closure is invalid: {error}"))
}

#[cfg(test)]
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

// @sxb-wire-bindings-begin live_runtime_company_rekey.rs
#[path = "wire_generated/live_runtime_company_rekey.rs"]
mod _sxb_wire_generated_live_runtime_company_rekey;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_rekey::*;
// @sxb-wire-bindings-end live_runtime_company_rekey.rs

#[cfg(test)]
mod tests {
    use super::rekey_company_catalog_history;
    use serde_json::{json, Value};
    use std::collections::BTreeMap;
    use sxb_application::{
        decode_live_cash_stock_snapshot, decode_live_cash_stock_snapshot_binary,
        encode_live_cash_stock_snapshot_binary, CompanyCatalogRustRekeyV1,
    };
    use sxb_corporate::{
        decode_dividend_runtime_snapshot_binary, encode_dividend_runtime_snapshot_binary,
        DividendIncomeDomainKindV1, DividendMonthlyReportClaimLineV1, DividendRuntimeOwnerV1,
    };
    use sxb_funds::{
        encode_fund_book_binary, encode_fund_runtime_snapshot_binary, FundCalendarPolicyV1,
        FundDefinitionV1, FundFeePolicyV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
    };
    use sxb_products::{
        encode_commodity_quotes_binary, encode_product_catalog_binary, CommodityListingPolicyV1,
        CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1, CommodityRegistryV1,
        ExchangeVenuePolicyV1, ProductCatalogSnapshotV1, ProductCatalogV1,
    };
    use sxb_types::Money;

    fn fixture_runtime_snapshot(
    ) -> Result<sxb_application::LiveCashStockSnapshotV1, Box<dyn std::error::Error>> {
        let initialized: Value = serde_json::from_str(&super::super::initialize_test_fixture())?;
        let handle = initialized["handleId"]
            .as_u64()
            .ok_or("initialize handleId is missing")?;
        let snapshot: Value = serde_json::from_str(&super::super::snapshot(handle))?;
        let runtime_json = snapshot["snapshotJson"]
            .as_str()
            .ok_or("runtime snapshotJson is missing")?;
        let decoded = decode_live_cash_stock_snapshot(runtime_json)?;
        super::super::close(handle);
        Ok(decoded)
    }

    #[test]
    fn rekey_operation_rebuilds_v6_payloads_and_fails_closed_on_missing_mapping(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source_live = fixture_runtime_snapshot()?;
        let canonical_live = encode_live_cash_stock_snapshot_binary(&source_live)?;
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
        let catalog_snapshot = encode_product_catalog_binary(catalog.catalog())?;
        let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
        let quotes_snapshot = encode_commodity_quotes_binary(&quotes)?;
        let mut dividend = DividendRuntimeOwnerV1::new("abi-rekey-dividends".to_owned())?;
        dividend.advance_to(1)?;
        dividend.claim_monthly_report_period(
            "account-rekey",
            30,
            true,
            "monthly-dividend-value-yield-v1",
            &[DividendMonthlyReportClaimLineV1::new(
                "equity:aaa".to_owned(),
                100,
                10_000_000,
                100_000,
                false,
            )?],
        )?;
        let dividend_snapshot = encode_dividend_runtime_snapshot_binary(&dividend)?;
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
            "liveRuntimeSnapshot": canonical_live,
            "productCatalogSnapshot": catalog_snapshot,
            "productQuoteSnapshot": quotes_snapshot,
            "dividendRuntimeSnapshot": dividend_snapshot,
            "mapping": mapping,
        });
        let response: Value =
            serde_json::from_str(&rekey_company_catalog_history(&request.to_string()))?;
        assert_eq!(response["status"], "REKEYED");
        assert_eq!(response["historyEncodingVersion"], 6);
        let migrated_live: Vec<u8> =
            serde_json::from_value(response["liveRuntimeSnapshot"].clone())?;
        let migrated_snapshot = decode_live_cash_stock_snapshot_binary(&migrated_live)?;
        assert_eq!(migrated_snapshot.schema_version(), 2);
        assert_ne!(migrated_live, canonical_live);
        let migrated_dividend_snapshot: Vec<u8> =
            serde_json::from_value(response["dividendRuntimeSnapshot"].clone())?;
        let migrated_dividend =
            decode_dividend_runtime_snapshot_binary(&migrated_dividend_snapshot)?;
        let migrated_domain = migrated_dividend
            .domain_claim("account-rekey", "eq.portable.aaa", 0)
            .ok_or("migrated dividend domain claim is missing")?;
        assert_eq!(
            migrated_domain.domain(),
            DividendIncomeDomainKindV1::MonthlyReport
        );
        assert!(migrated_dividend
            .domain_claim("account-rekey", "equity:aaa", 0)
            .is_none());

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
        let source_live = fixture_runtime_snapshot()?;
        let canonical_live = encode_live_cash_stock_snapshot_binary(&source_live)?;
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
        let catalog_snapshot = encode_product_catalog_binary(catalog.catalog())?;
        let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
        let quotes_snapshot = encode_commodity_quotes_binary(&quotes)?;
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
        let fund_book_snapshot = encode_fund_book_binary(fund_runtime.book())?;
        let fund_runtime_snapshot = encode_fund_runtime_snapshot_binary(&fund_runtime)?;
        let mut dividend = DividendRuntimeOwnerV1::new("abi-rekey-v6".to_owned())?;
        dividend.advance_to(1)?;
        let dividend_snapshot = encode_dividend_runtime_snapshot_binary(&dividend)?;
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
                "liveRuntimeSnapshot": canonical_live,
                "productCatalogSnapshot": catalog_snapshot,
                "productQuoteSnapshot": quotes_snapshot,
                "fundBookSnapshot": fund_book_snapshot,
                "fundRuntimeSnapshot": fund_runtime_snapshot,
                "mapping": mapping,
            });
            if with_dividend {
                request["dividendRuntimeSnapshot"] = json!(dividend_snapshot);
            }
            let response: Value =
                serde_json::from_str(&rekey_company_catalog_history(&request.to_string()))?;
            assert_eq!(response["status"], "REKEYED");
            assert_eq!(response["historyEncodingVersion"], expected_version);
            assert_eq!(response["fundBookSnapshot"], json!(&fund_book_snapshot));
            assert_eq!(
                response["fundRuntimeSnapshot"],
                json!(&fund_runtime_snapshot)
            );
            if with_dividend {
                assert_eq!(
                    response.get("dividendRuntimeSnapshot"),
                    Some(&json!(&dividend_snapshot))
                );
            } else {
                assert!(response.get("dividendRuntimeSnapshot").is_none());
            }
        }
        Ok(())
    }
}
