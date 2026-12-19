//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/rust_authority_save_snapshot.rs
//! Crate：sxb-application
//!
//! 职责：
//!   验证 Rust 权威快照在 HISTORY 中携带 live runtime，并绑定 JOURNAL provenance、六域复合哈希和根清单。
//!   同时验证可选产品目录的 HISTORY owner v2、商品报价 v3 往返和 v1 旧载荷兼容。
//!
//! 边界与不变量：
//!   只使用现有 owner fixture 和严格公开 codec，不访问 Java、JNI、物理映射或 Gradle。
//!
//! 已知风险：
//!   跨代 provenance、live/ACCOUNTS 一致性及悬空公司、终止引用必须持续覆盖。
//!
//! 最近修改：2026-12-08 22:20:00 +08:00
//! SXB-RUST-FILE-HEADER:END
use std::collections::BTreeMap;
use sxb_application::{
    decode_live_cash_stock_snapshot, decode_runtime_fill_portfolio_snapshot,
    decode_rust_authority_save_snapshot, decode_sector_bourse_journal,
    dividend_accrual_transaction, encode_rust_authority_save_snapshot, CompanyCatalogRustRekeyV1,
    HistoryPartV1, LiveCashStockRuntimeV1, RustAuthorityDomainReadinessV1,
    RustAuthorityHistoryOwnerV1, RustAuthorityJournalOwnerV1, RustAuthoritySaveErrorCodeV1,
    RustAuthoritySaveSnapshotV1, RUST_AUTHORITY_DOMAIN_ROUTES_V1,
};
use sxb_corporate::{
    decode_company_lifecycle_snapshot, DividendActionV1, DividendPaymentItemV1,
    DividendPositionSnapshotV1, DividendRuntimeOwnerV1,
};
use sxb_ledger::{CommitResult, InMemoryLedger};
use sxb_orders::InMemoryOrderOwner;
use sxb_positions::InMemoryPositionLotStore;
use sxb_products::{
    CommodityListingPolicyV1, CommodityQuoteRegistryV1, CommodityQuoteSnapshotV1,
    CommodityRegistryV1, ExchangeVenuePolicyV1, IndexComponentV1, IndexDefinitionV1, IndexKindV1,
    ProductCatalogSnapshotV1, ProductCatalogV1,
};
use sxb_settlement::{
    decode_termination_event_snapshot, decode_termination_store_snapshot,
    TerminationEventSnapshotV1, TerminationStoreSnapshotV1,
};
use sxb_statestore::{
    decode_root, encode_domain_placeholder, AccountsPartV1, GenerationDomain, GenerationManifest,
    RootEnvelope, StateStoreError,
};
use sxb_types::{GenerationId, Money};

const LIVE_JSON: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");
const JOURNAL_JSON: &str = include_str!("../../../fixtures/journal/sector-bourse-journal-v1.json");
const COMPANY_JSON: &str =
    include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
const MARKET_JSON: &str =
    include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
const LEGACY_HISTORY_JSON: &str =
    include_str!("../../../fixtures/statestore/history-legacy-v1.json");
const TERMINATION_EVENT_JSON: &str =
    include_str!("../../../fixtures/settlement/termination-event-snapshot-v1.json");
const TERMINATION_STORE_JSON: &str =
    include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");
const ROOT_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");
const GOLDEN_VALUES: &str =
    include_str!("../../../fixtures/save/rust-authority-save-snapshot-v1.properties");

fn canonical(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn golden_value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
    GOLDEN_VALUES
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing golden key {key}").into())
}

#[test]
fn history_owner_v2_round_trips_product_catalog_and_keeps_v1_encoding_compatible(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let legacy = components.history(None)?;
    let legacy_encoded = legacy.encode()?;
    assert!(!legacy_encoded.contains("product_catalog_payload"));
    assert_eq!(
        RustAuthorityHistoryOwnerV1::decode(&legacy_encoded, components.generation)?.encode()?,
        legacy_encoded
    );

    let catalog = ProductCatalogV1::empty(
        CommodityListingPolicyV1::current_default()?,
        ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
    )?;
    let catalog = ProductCatalogSnapshotV1::new(catalog)?;
    let owner = RustAuthorityHistoryOwnerV1::new_with_product_catalog(
        components.generation,
        components.live.clone(),
        catalog.clone(),
        None,
    )?;
    let encoded = owner.encode()?;
    assert!(encoded.contains("product_catalog_payload"));
    let decoded = RustAuthorityHistoryOwnerV1::decode(&encoded, components.generation)?;
    assert_eq!(decoded.product_catalog(), Some(&catalog));
    assert_eq!(decoded.encode()?, encoded);
    Ok(())
}

#[test]
fn history_owner_v3_round_trips_product_quotes_and_requires_catalog(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let catalog = ProductCatalogV1::empty(
        CommodityListingPolicyV1::current_default()?,
        ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
    )?;
    let catalog = ProductCatalogSnapshotV1::new(catalog)?;
    let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
    let owner = RustAuthorityHistoryOwnerV1::new_with_product_state(
        components.generation,
        components.live.clone(),
        catalog.clone(),
        quotes.clone(),
        None,
    )?;
    let encoded = owner.encode()?;
    assert!(encoded.contains("product_quote_payload"));
    let decoded = RustAuthorityHistoryOwnerV1::decode(&encoded, components.generation)?;
    assert_eq!(decoded.product_catalog(), Some(&catalog));
    assert_eq!(decoded.product_quotes(), Some(&quotes));
    assert_eq!(decoded.encode()?, encoded);

    let tampered = encoded.replacen(
        decoded
            .product_quote_payload_hash()
            .ok_or("quote hash missing")?,
        &"0".repeat(64),
        1,
    );
    assert!(RustAuthorityHistoryOwnerV1::decode(&tampered, components.generation).is_err());
    Ok(())
}

#[test]
fn history_owner_v4_round_trips_fund_book_with_product_state(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let catalog = ProductCatalogV1::empty(
        CommodityListingPolicyV1::current_default()?,
        ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
    )?;
    let catalog = ProductCatalogSnapshotV1::new(catalog)?;
    let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
    let fund = sxb_funds::FundBookV1::empty()?;
    let owner = RustAuthorityHistoryOwnerV1::new_with_fund_book(
        components.generation,
        components.live.clone(),
        catalog.clone(),
        quotes.clone(),
        fund.clone(),
        None,
    )?;
    let encoded = owner.encode()?;
    assert!(encoded.contains("fund_book_payload"));
    let decoded = RustAuthorityHistoryOwnerV1::decode(&encoded, components.generation)?;
    assert_eq!(decoded.fund_book(), Some(&fund));
    assert_eq!(decoded.encode()?, encoded);
    Ok(())
}

#[test]
fn history_owner_v5_round_trips_fund_runtime_and_rejects_book_mismatch(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let catalog = ProductCatalogV1::empty(
        CommodityListingPolicyV1::current_default()?,
        ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
    )?;
    let catalog = ProductCatalogSnapshotV1::new(catalog)?;
    let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
    let fee = sxb_funds::FundFeePolicyV1::new(0, 0, 0)?;
    let calendar = sxb_funds::FundCalendarPolicyV1::stage5_default()?;
    let quota =
        sxb_funds::FundQuotaPolicyV1::new(sxb_types::Money::from_whole_credits(1_000)?, 1_000)?;
    let runtime = sxb_funds::FundRuntimeOwnerV1::new(
        "history-v5-runtime".to_owned(),
        sxb_funds::FundDefinitionV1::stage5_composite_index(
            "history-index".to_owned(),
            fee,
            calendar,
            quota,
        )?,
        sxb_funds::FundDefinitionV1::stage5_money_market(
            "history-money-market".to_owned(),
            fee,
            calendar,
            quota,
        )?,
    )?;
    let fund = runtime.book().clone();
    let owner = RustAuthorityHistoryOwnerV1::new_with_fund_runtime(
        components.generation,
        components.live.clone(),
        catalog,
        quotes,
        fund.clone(),
        runtime.clone(),
        None,
    )?;
    let encoded = owner.encode()?;
    assert!(encoded.contains("fund_runtime_payload"));
    let decoded = RustAuthorityHistoryOwnerV1::decode(&encoded, components.generation)?;
    assert_eq!(decoded.fund_book(), Some(&fund));
    assert_eq!(decoded.fund_runtime(), Some(&runtime));
    assert_eq!(decoded.encode()?, encoded);

    let mismatched = RustAuthorityHistoryOwnerV1::new_with_fund_runtime(
        components.generation,
        components.live.clone(),
        ProductCatalogSnapshotV1::new(ProductCatalogV1::empty(
            CommodityListingPolicyV1::current_default()?,
            ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
        )?)?,
        CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?),
        sxb_funds::FundBookV1::empty()?,
        runtime,
        None,
    );
    assert!(mismatched.is_err());
    Ok(())
}

#[test]
fn history_owner_v6_round_trips_dividend_runtime_with_fund_state(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let catalog = ProductCatalogSnapshotV1::new(ProductCatalogV1::empty(
        CommodityListingPolicyV1::current_default()?,
        ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
    )?)?;
    let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
    let fee = sxb_funds::FundFeePolicyV1::new(0, 0, 0)?;
    let calendar = sxb_funds::FundCalendarPolicyV1::stage5_default()?;
    let quota =
        sxb_funds::FundQuotaPolicyV1::new(sxb_types::Money::from_whole_credits(1_000)?, 1_000)?;
    let fund_runtime = sxb_funds::FundRuntimeOwnerV1::new(
        "history-v6-funds".to_owned(),
        sxb_funds::FundDefinitionV1::stage5_composite_index(
            "history-v6-index".to_owned(),
            fee,
            calendar,
            quota,
        )?,
        sxb_funds::FundDefinitionV1::stage5_money_market(
            "history-v6-money-market".to_owned(),
            fee,
            calendar,
            quota,
        )?,
    )?;
    let fund_book = fund_runtime.book().clone();
    let mut dividend_runtime =
        sxb_corporate::DividendRuntimeOwnerV1::new("history-v6-dividends".to_owned())?;
    dividend_runtime.advance_to(1)?;
    let owner = RustAuthorityHistoryOwnerV1::new_with_fund_runtime_and_dividend_runtime(
        components.generation,
        components.live.clone(),
        catalog,
        quotes,
        Some(fund_book.clone()),
        Some(fund_runtime.clone()),
        dividend_runtime.clone(),
        None,
    )?;
    let encoded = owner.encode()?;
    assert!(encoded.contains("dividend_runtime_payload"));
    let decoded = RustAuthorityHistoryOwnerV1::decode(&encoded, components.generation)?;
    assert_eq!(decoded.fund_book(), Some(&fund_book));
    assert_eq!(decoded.fund_runtime(), Some(&fund_runtime));
    assert_eq!(decoded.dividend_runtime(), Some(&dividend_runtime));
    assert_eq!(decoded.encode()?, encoded);
    Ok(())
}

#[test]
fn history_owner_rekey_company_catalog_rebuilds_all_payloads_and_restores_live_runtime(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let registry = CommodityRegistryV1::new(
        CommodityListingPolicyV1::current_default()?,
        ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
    );
    let catalog = ProductCatalogSnapshotV1::new(ProductCatalogV1::new(
        registry,
        vec![IndexDefinitionV1::new(
            "sector-rekey-index".to_owned(),
            "index.sector.rekey".to_owned(),
            IndexKindV1::Industry,
            vec![
                IndexComponentV1::new("equity:aaa".to_owned(), 600_000)?,
                IndexComponentV1::new("sector-bourse:future:alpha".to_owned(), 400_000)?,
            ],
        )?],
    )?)?;
    let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
    let mut dividends = DividendRuntimeOwnerV1::new("history-rekey-dividends".to_owned())?;
    dividends.register_action(DividendActionV1::new(
        "dividend-rekey-test".to_owned(),
        "company.legacy".to_owned(),
        "equity:aaa".to_owned(),
        1,
        2,
        3,
        4,
        Money::from_whole_credits(1)?,
    )?)?;
    dividends.advance_to(1)?;
    let owner = RustAuthorityHistoryOwnerV1::new_with_fund_runtime_and_dividend_runtime(
        components.generation,
        components.live.clone(),
        catalog.clone(),
        quotes.clone(),
        None,
        None,
        dividends.clone(),
        None,
    )?;
    let source_encoded = owner.encode()?;

    let instrument_ids = BTreeMap::from([
        ("equity:aaa".to_owned(), "eq.portable.aaa".to_owned()),
        ("equity:bbb".to_owned(), "equity:bbb".to_owned()),
    ]);
    let company_ids =
        BTreeMap::from([("company.legacy".to_owned(), "company.portable".to_owned())]);
    let impact_state_hashes = BTreeMap::from([("b".repeat(64), "1".repeat(64))]);
    let participant_open_input_hashes = BTreeMap::from([("e".repeat(64), "2".repeat(64))]);
    let migrated_positions = components
        .live
        .positions()
        .rekey_company_catalog(&instrument_ids)?;
    let mut position_payload_hashes = BTreeMap::new();
    for (account_id, legacy_account) in components.live.positions().accounts() {
        let migrated_account = migrated_positions
            .accounts()
            .get(account_id)
            .ok_or("migrated position account is missing")?;
        if legacy_account.payload_hash() != migrated_account.payload_hash() {
            position_payload_hashes.insert(
                legacy_account.payload_hash().to_owned(),
                migrated_account.payload_hash().to_owned(),
            );
        }
    }
    let rekey = CompanyCatalogRustRekeyV1 {
        instrument_ids,
        company_ids,
        impact_state_hashes,
        participant_open_input_hashes,
        position_payload_hashes,
        ..CompanyCatalogRustRekeyV1::default()
    };

    let migrated = owner.rekey_company_catalog(&rekey)?;
    assert_eq!(
        owner.encode()?,
        source_encoded,
        "source HISTORY owner must remain immutable"
    );
    let migrated_encoded = migrated.encode()?;
    assert_ne!(migrated_encoded, source_encoded);
    assert_eq!(
        RustAuthorityHistoryOwnerV1::decode(&migrated_encoded, components.generation)?,
        migrated
    );
    assert_eq!(
        LiveCashStockRuntimeV1::restore(migrated.live_runtime().clone())?.capture_snapshot()?,
        migrated.live_runtime().clone()
    );
    assert_ne!(migrated.owner_hash(), owner.owner_hash());
    assert_ne!(
        migrated.live_runtime_payload_hash(),
        owner.live_runtime_payload_hash()
    );
    assert_ne!(
        migrated.product_catalog_payload_hash(),
        owner.product_catalog_payload_hash()
    );
    assert_ne!(
        migrated.dividend_runtime_payload_hash(),
        owner.dividend_runtime_payload_hash()
    );

    let quote = migrated
        .live_runtime()
        .quotes()
        .values()
        .find(|quote| quote.instrument_id() == "eq.portable.aaa")
        .ok_or("migrated quote is missing")?;
    assert_eq!(quote.impact_state_hash(), "1".repeat(64));
    assert_eq!(quote.participant_open_input_hash(), "2".repeat(64));
    assert_eq!(
        quote.market_base_snapshot_hash(),
        "d".repeat(64),
        "market-base hash is immutable historical provenance"
    );
    assert_eq!(
        quote.participant_liquidity_input_hash(),
        "f".repeat(64),
        "participant liquidity input hash is immutable historical provenance"
    );
    assert!(migrated
        .live_runtime()
        .quotes()
        .values()
        .all(|quote| quote.instrument_id() != "equity:aaa"));
    assert!(migrated
        .live_runtime()
        .orders()
        .orders()
        .iter()
        .all(|order| order.instrument_id() != "equity:aaa"));
    assert!(migrated
        .live_runtime()
        .positions()
        .accounts()
        .values()
        .flat_map(|account| account.lots())
        .all(|lot| lot.instrument_id() != "equity:aaa"));

    let migrated_catalog = migrated
        .product_catalog()
        .ok_or("migrated product catalog is missing")?;
    let migrated_index = migrated_catalog
        .catalog()
        .indices()
        .get("sector-rekey-index")
        .ok_or("migrated index is missing")?;
    assert_eq!(
        migrated_index
            .components()
            .iter()
            .map(IndexComponentV1::instrument_id)
            .collect::<Vec<_>>(),
        vec!["eq.portable.aaa", "sector-bourse:future:alpha"]
    );
    assert_ne!(migrated_catalog.state_hash(), catalog.state_hash());
    let migrated_dividend = migrated
        .dividend_runtime()
        .and_then(|runtime| runtime.registry().action("dividend-rekey-test"))
        .ok_or("migrated dividend action is missing")?;
    assert_eq!(migrated_dividend.company_id(), "company.portable");
    assert_eq!(migrated_dividend.instrument_id(), "eq.portable.aaa");
    assert_ne!(
        migrated_dividend.action_hash(),
        dividends
            .registry()
            .action("dividend-rekey-test")
            .ok_or("source dividend action is missing")?
            .action_hash()
    );

    let mut missing_instrument = rekey.clone();
    missing_instrument.instrument_ids.remove("equity:aaa");
    assert!(owner.rekey_company_catalog(&missing_instrument).is_err());
    let mut missing_impact = rekey.clone();
    missing_impact.impact_state_hashes.clear();
    assert!(owner.rekey_company_catalog(&missing_impact).is_err());
    let mut missing_company = rekey;
    missing_company.company_ids.clear();
    assert!(owner.rekey_company_catalog(&missing_company).is_err());
    Ok(())
}

#[test]
fn history_rekey_dividend_transactions_are_idempotent_across_owner_remap(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let mut runtime = LiveCashStockRuntimeV1::restore(components.live.clone())?;
    let catalog = ProductCatalogSnapshotV1::new(ProductCatalogV1::empty(
        CommodityListingPolicyV1::current_default()?,
        ExchangeVenuePolicyV1::new("sector-bourse".to_owned(), "core".to_owned(), Vec::new())?,
    )?)?;
    let quotes = CommodityQuoteSnapshotV1::new(CommodityQuoteRegistryV1::empty()?);
    let mut dividends = DividendRuntimeOwnerV1::new("history-rekey-cross-owner".to_owned())?;
    dividends.register_action(DividendActionV1::new(
        "dividend-cross-owner".to_owned(),
        "company.legacy".to_owned(),
        "equity:aaa".to_owned(),
        1,
        2,
        3,
        4,
        Money::from_whole_credits(1)?,
    )?)?;
    dividends.advance_to(1)?;
    dividends.advance_to(2)?;
    let mut positions = DividendPositionSnapshotV1::new();
    positions.insert(
        "equity:aaa".to_owned(),
        BTreeMap::from([("acct-alpha".to_owned(), 3)]),
    );
    let frozen = dividends.freeze_record_day("dividend-cross-owner", 2, &positions)?;
    let legacy_claim = frozen
        .claims()
        .iter()
        .find(|claim| claim.account_id() == "acct-alpha")
        .ok_or("legacy long claim is missing")?
        .clone();
    assert_eq!(
        runtime.commit_dividend_transaction(dividend_accrual_transaction(&legacy_claim, 3)?)?,
        CommitResult::Committed
    );
    dividends.advance_to(4)?;
    let legacy_item = dividends
        .prepare_payment_batch("dividend-cross-owner")?
        .items()
        .iter()
        .find(|item| item.account_id() == "acct-alpha")
        .ok_or("legacy long payment item is missing")?
        .clone();
    assert_eq!(
        runtime.settle_dividend_payment(&mut dividends, &legacy_item)?,
        CommitResult::Committed
    );
    let source_live = runtime.capture_snapshot()?;
    let owner = RustAuthorityHistoryOwnerV1::new_with_fund_runtime_and_dividend_runtime(
        components.generation,
        source_live.clone(),
        catalog,
        quotes,
        None,
        None,
        dividends,
        None,
    )?;

    let instrument_ids = BTreeMap::from([
        ("equity:aaa".to_owned(), "eq.portable.aaa".to_owned()),
        ("equity:bbb".to_owned(), "equity:bbb".to_owned()),
    ]);
    let company_ids =
        BTreeMap::from([("company.legacy".to_owned(), "company.portable".to_owned())]);
    let migrated_positions = source_live
        .positions()
        .rekey_company_catalog(&instrument_ids)?;
    let mut position_payload_hashes = BTreeMap::new();
    for (account_id, legacy_account) in source_live.positions().accounts() {
        let migrated_account = migrated_positions
            .accounts()
            .get(account_id)
            .ok_or("migrated position account is missing")?;
        if legacy_account.payload_hash() != migrated_account.payload_hash() {
            position_payload_hashes.insert(
                legacy_account.payload_hash().to_owned(),
                migrated_account.payload_hash().to_owned(),
            );
        }
    }
    let rekey = CompanyCatalogRustRekeyV1 {
        instrument_ids,
        company_ids,
        impact_state_hashes: BTreeMap::from([("b".repeat(64), "1".repeat(64))]),
        participant_open_input_hashes: BTreeMap::from([("e".repeat(64), "2".repeat(64))]),
        position_payload_hashes,
        ..CompanyCatalogRustRekeyV1::default()
    };
    let migrated = owner.rekey_company_catalog(&rekey)?;
    let mut migrated_runtime = LiveCashStockRuntimeV1::restore(migrated.live_runtime().clone())?;
    let migrated_dividends = migrated
        .dividend_runtime()
        .ok_or("migrated dividend runtime is missing")?
        .clone();
    let migrated_claim = migrated_dividends
        .registry()
        .claims()
        .values()
        .find(|claim| {
            claim.action_id() == "dividend-cross-owner" && claim.account_id() == "acct-alpha"
        })
        .ok_or("migrated long claim is missing")?;
    assert_eq!(migrated_claim.instrument_id(), "eq.portable.aaa");
    assert_ne!(migrated_claim.claim_id(), legacy_claim.claim_id());

    let before_accrual_replay = migrated_runtime.capture_snapshot()?.state_hash().to_owned();
    assert_eq!(
        migrated_runtime
            .commit_dividend_transaction(dividend_accrual_transaction(migrated_claim, 3)?)?,
        CommitResult::Replayed
    );
    assert_eq!(
        migrated_runtime.capture_snapshot()?.state_hash(),
        before_accrual_replay
    );

    let migrated_item =
        DividendPaymentItemV1::from_claim_cumulative(migrated_claim, Money::zero())?;
    let mut migrated_dividends = migrated_dividends;
    let before_payment_replay = migrated_runtime.capture_snapshot()?.state_hash().to_owned();
    assert_eq!(
        migrated_runtime.settle_dividend_payment(&mut migrated_dividends, &migrated_item)?,
        CommitResult::Replayed
    );
    assert_eq!(
        migrated_runtime.capture_snapshot()?.state_hash(),
        before_payment_replay
    );
    Ok(())
}

struct Components {
    generation: GenerationId,
    live: sxb_application::LiveCashStockSnapshotV1,
    accounts: AccountsPartV1,
    opening: sxb_application::OpeningBalanceIntentJournalSnapshotV1,
    wallet: sxb_application::WalletSagaJournalSnapshotV1,
    company: sxb_corporate::CompanyLifecycleSnapshotV1,
    market: sxb_application::RuntimeFillPortfolioSnapshotV1,
}

impl Components {
    fn load() -> Result<Self, Box<dyn std::error::Error>> {
        let generation = GenerationId::parse("0000000001")?;
        let live = decode_live_cash_stock_snapshot(canonical(LIVE_JSON))?;
        let accounts = AccountsPartV1::new(
            "runtime-rust-authority".to_owned(),
            generation,
            vec![
                "org.sectorbourse.ledger".to_owned(),
                "org.sectorbourse.orders".to_owned(),
                "org.sectorbourse.positions".to_owned(),
            ],
            "a".repeat(64),
            live.reservation_policy().clone(),
            live.positions().clone(),
            live.orders().clone(),
            live.ledger().clone(),
        )?;
        let journal = decode_sector_bourse_journal(canonical(JOURNAL_JSON))?;
        let company = decode_company_lifecycle_snapshot(canonical(COMPANY_JSON))?;
        let market = decode_runtime_fill_portfolio_snapshot(canonical(MARKET_JSON))?;
        Ok(Self {
            generation,
            live,
            accounts,
            opening: journal.opening_balance().clone(),
            wallet: journal.wallet_journal().clone(),
            company,
            market,
        })
    }

    fn history(
        &self,
        legacy: Option<&str>,
    ) -> Result<RustAuthorityHistoryOwnerV1, Box<dyn std::error::Error>> {
        Ok(RustAuthorityHistoryOwnerV1::new(
            self.generation,
            self.live.clone(),
            legacy,
        )?)
    }

    fn journal(&self) -> Result<RustAuthorityJournalOwnerV1, Box<dyn std::error::Error>> {
        Ok(RustAuthorityJournalOwnerV1::new(
            self.generation,
            self.opening.clone(),
            self.wallet.clone(),
        )?)
    }

    fn snapshot(
        &self,
        legacy: Option<&str>,
    ) -> Result<RustAuthoritySaveSnapshotV1, Box<dyn std::error::Error>> {
        let events = TerminationEventSnapshotV1::empty()?;
        let store = TerminationStoreSnapshotV1::empty()?;
        self.snapshot_with(&events, &store, legacy)
    }

    fn snapshot_with(
        &self,
        events: &TerminationEventSnapshotV1,
        store: &TerminationStoreSnapshotV1,
        legacy: Option<&str>,
    ) -> Result<RustAuthoritySaveSnapshotV1, Box<dyn std::error::Error>> {
        Ok(RustAuthoritySaveSnapshotV1::new(
            self.generation,
            self.history(legacy)?,
            self.journal()?,
            self.accounts.clone(),
            self.company.clone(),
            events.clone(),
            store.clone(),
            self.market.clone(),
        )?)
    }
}

fn root_for_manifest(manifest: &GenerationManifest) -> Result<RootEnvelope, StateStoreError> {
    let template = decode_root(canonical(ROOT_JSON))?;
    RootEnvelope::draft(
        template.root_schema_version(),
        5,
        1,
        1,
        13,
        template.metadata().clone(),
        Some(manifest.clone()),
        None,
        None,
        None,
    )?
    .bind_root_commit_id()
}

#[test]
fn golden_snapshot_round_trips_and_history_reconstructs_live_runtime(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let snapshot = components.snapshot(None)?;
    let encoded = encode_rust_authority_save_snapshot(&snapshot)?;
    let decoded = decode_rust_authority_save_snapshot(&encoded)?;
    assert_eq!(decoded, snapshot);
    assert_eq!(encode_rust_authority_save_snapshot(&decoded)?, encoded);
    assert_eq!(snapshot.schema_version(), 2);
    assert_eq!(snapshot.canonical_encoding_version(), 2);
    assert_eq!(snapshot.state_hash(), golden_value("SnapshotHash")?);
    assert_eq!(
        snapshot.history().owner_hash(),
        golden_value("HistoryOwnerHash")?
    );
    assert_eq!(
        snapshot.journal_owner().owner_hash(),
        golden_value("JournalOwnerHash")?
    );
    assert_eq!(
        snapshot.live_runtime().state_hash(),
        golden_value("LiveRuntimeStateHash")?
    );
    assert_eq!(
        snapshot.accounts().state_hash(),
        golden_value("AccountsStateHash")?
    );
    assert_eq!(
        snapshot.company_lifecycle().state_hash(),
        golden_value("CompanyLifecycleStateHash")?
    );
    assert_eq!(
        snapshot.market().state_hash(),
        golden_value("MarketStateHash")?
    );

    let parts = snapshot.to_generation_parts()?;
    let history = RustAuthorityHistoryOwnerV1::decode(
        parts
            .get(&GenerationDomain::History)
            .ok_or("missing HISTORY part")?,
        components.generation,
    )?;
    assert_eq!(history.live_runtime(), snapshot.live_runtime());
    let journal = RustAuthorityJournalOwnerV1::decode(
        parts
            .get(&GenerationDomain::Journal)
            .ok_or("missing JOURNAL part")?,
        components.generation,
    )?;
    assert_eq!(journal, *snapshot.journal_owner());
    assert_eq!(
        RUST_AUTHORITY_DOMAIN_ROUTES_V1[0].domain(),
        GenerationDomain::History
    );
    assert!(snapshot
        .domain_statuses()
        .iter()
        .all(|status| status.readiness() == RustAuthorityDomainReadinessV1::Ready));
    Ok(())
}

#[test]
fn six_domain_assembly_exposes_live_owner_and_binds_root_manifest(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let snapshot = components.snapshot(Some(canonical(LEGACY_HISTORY_JSON)))?;
    let assembled = snapshot.assemble_generation("save-attempt-rust-authority".to_owned())?;
    assert_eq!(assembled.assembly().part_set().parts().len(), 6);
    assert_eq!(
        assembled.assembly().owners().live_runtime(),
        Some(snapshot.live_runtime())
    );
    assert_eq!(
        assembled.assembly().owners().journal_authority(),
        Some(snapshot.journal_owner())
    );
    assert!(matches!(
        assembled.assembly().owners().history(),
        HistoryPartV1::RustAuthorityLive { value, .. }
            if value.legacy_history_payload() == Some(canonical(LEGACY_HISTORY_JSON))
    ));
    assert_eq!(
        assembled.binding().composite_state_hash(),
        snapshot.state_hash()
    );
    assert_eq!(
        assembled.binding().manifest_sha256(),
        assembled.assembly().manifest().manifest_sha256()
    );
    assert_eq!(assembled.binding().part_payload_sha256().len(), 6);

    let publication = snapshot.assemble_and_plan(
        "save-attempt-rust-authority".to_owned(),
        |manifest, binding| {
            assert_eq!(binding.composite_state_hash(), snapshot.state_hash());
            assert_eq!(binding.manifest_sha256(), manifest.manifest_sha256());
            root_for_manifest(manifest)
        },
    )?;
    assert_eq!(
        publication.publication_plan().manifest(),
        publication.assembly().assembly().manifest()
    );
    Ok(())
}

#[test]
fn cross_generation_history_and_journal_provenance_fail_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let generation_two = GenerationId::parse("0000000002")?;
    let history = components.history(None)?;
    let journal = components.journal()?;
    assert!(RustAuthorityHistoryOwnerV1::decode(&history.encode()?, generation_two).is_err());
    assert!(RustAuthorityJournalOwnerV1::decode(&journal.encode()?, generation_two).is_err());
    let cross_generation = RustAuthoritySaveSnapshotV1::new(
        generation_two,
        history,
        journal,
        components.accounts.clone(),
        components.company.clone(),
        TerminationEventSnapshotV1::empty()?,
        TerminationStoreSnapshotV1::empty()?,
        components.market.clone(),
    )
    .err()
    .ok_or("cross-generation composite unexpectedly succeeded")?;
    assert_eq!(
        cross_generation.code(),
        RustAuthoritySaveErrorCodeV1::GenerationMismatch
    );

    let placeholder = encode_domain_placeholder(GenerationDomain::History)?;
    assert!(RustAuthorityHistoryOwnerV1::new(
        components.generation,
        components.live.clone(),
        Some(&placeholder)
    )
    .is_err());
    Ok(())
}

#[test]
fn live_value_must_equal_accounts_projection() -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let ledger = InMemoryLedger::new().capture_snapshot()?;
    let positions = InMemoryPositionLotStore::empty().capture_snapshot()?;
    let orders = InMemoryOrderOwner::empty()?.capture_snapshot();
    let empty_accounts = AccountsPartV1::new(
        "runtime-rust-authority".to_owned(),
        components.generation,
        vec![
            "org.sectorbourse.ledger".to_owned(),
            "org.sectorbourse.orders".to_owned(),
            "org.sectorbourse.positions".to_owned(),
        ],
        "b".repeat(64),
        components.live.reservation_policy().clone(),
        positions,
        orders,
        ledger,
    )?;
    let failure = RustAuthoritySaveSnapshotV1::new(
        components.generation,
        components.history(None)?,
        components.journal()?,
        empty_accounts,
        components.company.clone(),
        TerminationEventSnapshotV1::empty()?,
        TerminationStoreSnapshotV1::empty()?,
        components.market.clone(),
    )
    .err()
    .ok_or("non-equivalent live/ACCOUNTS projection unexpectedly succeeded")?;
    assert_eq!(failure.code(), RustAuthoritySaveErrorCodeV1::OwnerMismatch);
    Ok(())
}

#[test]
fn dangling_company_and_termination_references_fail_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let events = decode_termination_event_snapshot(canonical(TERMINATION_EVENT_JSON))?;
    let dangling_company = RustAuthoritySaveSnapshotV1::new(
        components.generation,
        components.history(None)?,
        components.journal()?,
        components.accounts.clone(),
        components.company.clone(),
        events,
        TerminationStoreSnapshotV1::empty()?,
        components.market.clone(),
    )
    .err()
    .ok_or("termination event with missing company unexpectedly succeeded")?;
    assert_eq!(
        dangling_company.code(),
        RustAuthoritySaveErrorCodeV1::DanglingReference
    );

    let store = decode_termination_store_snapshot(canonical(TERMINATION_STORE_JSON))?;
    let dangling_termination = RustAuthoritySaveSnapshotV1::new(
        components.generation,
        components.history(None)?,
        components.journal()?,
        components.accounts.clone(),
        components.company.clone(),
        TerminationEventSnapshotV1::empty()?,
        store,
        components.market.clone(),
    )
    .err()
    .ok_or("termination store with missing event unexpectedly succeeded")?;
    assert_eq!(
        dangling_termination.code(),
        RustAuthoritySaveErrorCodeV1::DanglingReference
    );
    Ok(())
}

#[test]
fn root_codec_rejects_missing_live_and_tampered_live_payload(
) -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let snapshot = components.snapshot(None)?;
    let encoded = encode_rust_authority_save_snapshot(&snapshot)?;
    assert!(decode_rust_authority_save_snapshot(&encoded.replacen('{', "{ ", 1)).is_err());
    assert!(
        decode_rust_authority_save_snapshot(&encoded.replacen('{', "{\"unexpected\":0,", 1))
            .is_err()
    );

    let mut missing_live: serde_json::Value = serde_json::from_str(&encoded)?;
    let history_owner = missing_live["history_owner"]
        .as_str()
        .ok_or("history owner is not a string")?;
    let duplicate_history = encoded.replacen(
        "\"history_owner\":",
        &format!(
            "\"history_owner\":{},\"history_owner\":",
            serde_json::to_string(history_owner)?
        ),
        1,
    );
    assert!(decode_rust_authority_save_snapshot(&duplicate_history).is_err());
    missing_live
        .as_object_mut()
        .ok_or("root is not an object")?
        .remove("history_owner");
    assert!(decode_rust_authority_save_snapshot(&serde_json::to_string(&missing_live)?).is_err());

    let mut missing_journal: serde_json::Value = serde_json::from_str(&encoded)?;
    missing_journal
        .as_object_mut()
        .ok_or("root is not an object")?
        .remove("journal_owner");
    assert!(
        decode_rust_authority_save_snapshot(&serde_json::to_string(&missing_journal)?).is_err()
    );

    let mut history_root: serde_json::Value = serde_json::from_str(&encoded)?;
    let mut history: serde_json::Value = serde_json::from_str(
        history_root["history_owner"]
            .as_str()
            .ok_or("history owner")?,
    )?;
    let mut live: serde_json::Value = serde_json::from_str(
        history["live_runtime_payload"]
            .as_str()
            .ok_or("live payload")?,
    )?;
    let changed_day = live["day_id"]
        .as_u64()
        .ok_or("live day is not an integer")?
        .checked_add(1)
        .ok_or("live day overflow")?;
    live["day_id"] = serde_json::Value::from(changed_day);
    history["live_runtime_payload"] = serde_json::Value::String(serde_json::to_string(&live)?);
    history_root["history_owner"] = serde_json::Value::String(serde_json::to_string(&history)?);
    assert!(decode_rust_authority_save_snapshot(&serde_json::to_string(&history_root)?).is_err());

    assert!(decode_rust_authority_save_snapshot(&encoded.replacen(
        snapshot.state_hash(),
        &"0".repeat(64),
        1
    ))
    .is_err());
    Ok(())
}

#[test]
fn root_builder_must_use_the_composite_bound_manifest() -> Result<(), Box<dyn std::error::Error>> {
    let components = Components::load()?;
    let snapshot = components.snapshot(None)?;
    let failure = snapshot
        .assemble_and_plan(
            "save-attempt-rust-authority".to_owned(),
            |manifest, _binding| {
                let foreign = GenerationManifest::build(
                    manifest.generation_id(),
                    "foreign-save-attempt".to_owned(),
                    manifest.parts().clone(),
                )?;
                root_for_manifest(&foreign)
            },
        )
        .err()
        .ok_or("root with an unbound manifest unexpectedly succeeded")?;
    assert_eq!(failure.code(), RustAuthoritySaveErrorCodeV1::RootBinding);
    Ok(())
}
