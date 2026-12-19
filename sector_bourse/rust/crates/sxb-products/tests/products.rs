//! 商品注册、交易所法域和指数产品的公开行为测试。
//!
//! 最近修改：2026-12-08 13:45:15 +08:00

use sxb_products::{
    decode_product_catalog, encode_product_catalog, CommodityAccessV1,
    CommodityCatalogObservationV1, CommodityContractPolicyV1, CommodityContractV1, CommodityKeyV1,
    CommodityListingPolicyV1, CommodityListingReasonV1, CommodityListingStateV1,
    CommodityObservationV1, CommodityRegistryV1, ExchangeVenuePolicyV1, IndexComponentPriceV1,
    IndexComponentV1, IndexDefinitionV1, IndexKindV1, ProductCatalogV1,
};
use sxb_types::{Price, Quantity};

fn key(source: &str, commodity: &str) -> Result<CommodityKeyV1, Box<dyn std::error::Error>> {
    Ok(CommodityKeyV1::new(
        source.to_owned(),
        commodity.to_owned(),
    )?)
}

fn venue() -> Result<ExchangeVenuePolicyV1, Box<dyn std::error::Error>> {
    Ok(ExchangeVenuePolicyV1::new(
        "sector-bourse".to_owned(),
        "core".to_owned(),
        vec![key("vanilla", "drugs")?],
    )?)
}

fn observation(
    commodity_key: CommodityKeyV1,
    as_of_game_day: u64,
    history: u32,
    active: u32,
    production: u32,
    demand: u32,
    scale: u64,
) -> Result<CommodityObservationV1, Box<dyn std::error::Error>> {
    Ok(CommodityObservationV1::new(
        commodity_key,
        0,
        as_of_game_day,
        history,
        active,
        production,
        demand,
        scale,
        true,
        true,
        false,
        false,
        false,
        false,
    )?)
}

#[test]
fn mature_commodity_becomes_listed_and_preserves_source_identity(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = CommodityListingPolicyV1::current_default()?;
    let mut registry = CommodityRegistryV1::new(policy, venue()?);
    let ore = key("vanilla", "ore")?;
    let record = registry.observe(observation(ore.clone(), 29, 30, 20, 2, 1, 100)?)?;
    assert_eq!(record.state(), CommodityListingStateV1::Listed);
    assert_eq!(record.reasons(), &[CommodityListingReasonV1::Qualified]);
    assert_eq!(registry.listed_keys(), vec![&ore]);

    let same_name_other_mod = key("other-mod", "ore")?;
    let record = registry.observe(observation(
        same_name_other_mod.clone(),
        29,
        30,
        20,
        2,
        1,
        100,
    )?)?;
    assert_eq!(record.state(), CommodityListingStateV1::Listed);
    assert_ne!(ore.canonical_key(), same_name_other_mod.canonical_key());
    Ok(())
}

#[test]
fn immature_or_non_economic_commodity_does_not_create_a_position(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = CommodityListingPolicyV1::current_default()?;
    let mut registry = CommodityRegistryV1::new(policy, venue()?);
    let ore = key("vanilla", "ore")?;
    let record = registry.observe(observation(ore, 10, 10, 5, 1, 1, 10)?)?;
    assert_eq!(record.state(), CommodityListingStateV1::SampleOnly);
    assert!(!record.state().allows_new_position());
    assert_eq!(
        record.reasons(),
        &[
            CommodityListingReasonV1::ActiveTradeDaysPending,
            CommodityListingReasonV1::HistoryPending,
        ]
    );
    assert!(record
        .reasons()
        .contains(&CommodityListingReasonV1::HistoryPending));
    assert!(record
        .reasons()
        .contains(&CommodityListingReasonV1::ActiveTradeDaysPending));

    let personnel = key("mod", "crew")?;
    let personnel_record = registry.observe(CommodityObservationV1::new(
        personnel, 0, 30, 30, 20, 1, 1, 100, true, true, false, false, true, false,
    )?)?;
    assert_eq!(
        personnel_record.state(),
        CommodityListingStateV1::SampleOnly
    );
    assert_eq!(
        personnel_record.reasons(),
        &[CommodityListingReasonV1::Personnel]
    );
    Ok(())
}

#[test]
fn venue_prohibition_and_local_restriction_are_distinct() -> Result<(), Box<dyn std::error::Error>>
{
    let venue = venue()?;
    let prohibited = key("vanilla", "drugs")?;
    let legal = key("vanilla", "ore")?;
    assert_eq!(
        venue.access_for(&prohibited, true),
        CommodityAccessV1::Suspended
    );
    assert_eq!(
        venue.access_for(&legal, false),
        CommodityAccessV1::LocalRestricted
    );
    assert_eq!(venue.access_for(&legal, true), CommodityAccessV1::Allowed);

    let policy = CommodityListingPolicyV1::current_default()?;
    let mut registry = CommodityRegistryV1::new(policy, venue);
    let record = registry.observe(observation(prohibited, 30, 30, 20, 1, 1, 100)?)?;
    assert_eq!(record.state(), CommodityListingStateV1::Suspended);
    assert_eq!(
        record.reasons(),
        &[CommodityListingReasonV1::VenueProhibited]
    );
    Ok(())
}

#[test]
fn missing_source_is_retained_as_suspended() -> Result<(), Box<dyn std::error::Error>> {
    let policy = CommodityListingPolicyV1::current_default()?;
    let mut registry = CommodityRegistryV1::new(policy, venue()?);
    let ore = key("vanilla", "ore")?;
    registry.observe(observation(ore.clone(), 30, 30, 20, 1, 1, 100)?)?;
    let missing = registry.mark_source_missing(&ore, 31)?;
    assert_eq!(missing.state(), CommodityListingStateV1::Suspended);
    assert_eq!(
        missing.reasons(),
        &[CommodityListingReasonV1::SourceMissing]
    );
    assert!(registry.record(&ore).is_some());
    assert!(registry.listed_keys().is_empty());
    assert!(registry
        .observe(observation(ore, 30, 30, 20, 1, 1, 100)?)
        .is_err());
    Ok(())
}

#[test]
fn commodity_contract_freezes_expiry_multiplier_and_manual_roll_boundary(
) -> Result<(), Box<dyn std::error::Error>> {
    let contract = CommodityContractV1::new(
        "ore-2026-01".to_owned(),
        key("vanilla", "ore")?,
        "commodity:vanilla:ore:2026-01".to_owned(),
        840,
        842,
        Quantity::from_units(100)?,
        "commodity-margin-v1".to_owned(),
    )?;
    assert!(contract.allows_new_position(840));
    assert!(!contract.allows_new_position(841));
    assert!(contract.is_last_trade_day(840));
    assert!(!contract.is_expired(841));
    assert!(contract.is_expired(842));
    assert_eq!(contract.multiplier_units().units(), 100);
    assert!(CommodityContractV1::new(
        "bad-series".to_owned(),
        key("vanilla", "ore")?,
        "commodity:bad".to_owned(),
        842,
        842,
        Quantity::from_units(1)?,
        "commodity-margin-v1".to_owned(),
    )
    .is_err());
    Ok(())
}

#[test]
fn current_contract_rolls_only_after_expiry_and_keeps_series_identity_stable(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = CommodityContractPolicyV1::current_default()?;
    let ore = key("vanilla", "ore")?;

    let first = policy.current_contract(&ore, 0)?;
    let same = policy.current_contract(&ore, 0)?;
    let settlement_only = policy.current_contract(&ore, 29)?;
    let next = policy.current_contract(&ore, 30)?;

    assert_eq!(first, same);
    assert_eq!(first.series_id(), settlement_only.series_id());
    assert_eq!(first.last_trade_game_day(), 28);
    assert_eq!(first.expiry_game_day(), 30);
    assert!(first.allows_new_position(28));
    assert!(!settlement_only.allows_new_position(29));
    assert!(!settlement_only.is_expired(29));
    assert!(settlement_only.is_expired(30));
    assert_ne!(first.series_id(), next.series_id());
    assert_ne!(
        first.contract_instrument_id(),
        next.contract_instrument_id()
    );
    assert_eq!(next.last_trade_game_day(), 58);
    assert_eq!(next.expiry_game_day(), 60);

    let changed_window = CommodityContractPolicyV1::new(
        "commodity-contract-v1".to_owned(),
        30,
        3,
        Quantity::from_units(100)?,
        "commodity-margin-v1".to_owned(),
    )?;
    assert_ne!(
        first.series_id(),
        changed_window.current_contract(&ore, 0)?.series_id()
    );
    let changed_multiplier = CommodityContractPolicyV1::new(
        "commodity-contract-v1".to_owned(),
        30,
        2,
        Quantity::from_units(200)?,
        "commodity-margin-v1".to_owned(),
    )?;
    assert_ne!(
        first.series_id(),
        changed_multiplier.current_contract(&ore, 0)?.series_id()
    );
    Ok(())
}

#[test]
fn invalid_commodity_contract_policy_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
    assert!(CommodityContractPolicyV1::new(
        "bad-cycle".to_owned(),
        1,
        1,
        Quantity::from_units(1)?,
        "commodity-margin-v1".to_owned(),
    )
    .is_err());
    assert!(CommodityContractPolicyV1::new(
        "bad-window".to_owned(),
        30,
        30,
        Quantity::from_units(1)?,
        "commodity-margin-v1".to_owned(),
    )
    .is_err());
    Ok(())
}

#[test]
fn catalog_current_contracts_only_include_listed_commodities(
) -> Result<(), Box<dyn std::error::Error>> {
    let listing = CommodityListingPolicyV1::current_default()?;
    let mut registry = CommodityRegistryV1::new(listing, venue()?);
    let listed = key("vanilla", "ore")?;
    let candidate = key("vanilla", "food")?;
    registry.observe(observation(listed.clone(), 29, 30, 20, 2, 1, 100)?)?;
    registry.observe(observation(candidate.clone(), 10, 10, 5, 1, 1, 10)?)?;
    let catalog = ProductCatalogV1::new(registry, Vec::new())?;
    let contracts =
        catalog.current_commodity_contracts(&CommodityContractPolicyV1::current_default()?, 29)?;

    assert_eq!(contracts.len(), 1);
    assert!(contracts.contains_key(&listed));
    assert!(!contracts.contains_key(&candidate));
    let listed_contract = contracts.get(&listed).ok_or("listed contract is missing")?;
    assert!(!listed_contract.allows_new_position(29));
    Ok(())
}

#[test]
fn index_definition_requires_normalized_weights_and_calculates_level(
) -> Result<(), Box<dyn std::error::Error>> {
    let component_a = IndexComponentV1::new("equity:a".to_owned(), 600_000)?;
    let component_b = IndexComponentV1::new("equity:b".to_owned(), 400_000)?;
    let definition = IndexDefinitionV1::new(
        "market-composite".to_owned(),
        "sxb.index.composite".to_owned(),
        IndexKindV1::Composite,
        vec![component_b, component_a],
    )?;
    assert!(definition.is_tradable_product());
    assert_eq!(definition.components()[0].instrument_id(), "equity:a");
    let level = definition.calculate_level(&[
        IndexComponentPriceV1::new("equity:b".to_owned(), Price::from_raw(200)?)?,
        IndexComponentPriceV1::new("equity:a".to_owned(), Price::from_raw(100)?)?,
    ])?;
    assert_eq!(level.raw(), 140);
    Ok(())
}

#[test]
fn index_definition_accepts_more_than_256_components_without_business_cap(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut components = Vec::new();
    for index in 0..300 {
        let weight = 3_333 + i64::from(index < 100);
        components.push(IndexComponentV1::new(
            format!("equity:c{index:03}"),
            u32::try_from(weight)?,
        )?);
    }
    let definition = IndexDefinitionV1::new(
        "market-composite".to_owned(),
        "sxb.index.composite".to_owned(),
        IndexKindV1::Composite,
        components,
    )?;
    assert_eq!(300, definition.components().len());
    Ok(())
}

#[test]
fn faction_index_is_read_only_and_incomplete_prices_are_rejected(
) -> Result<(), Box<dyn std::error::Error>> {
    let faction = IndexDefinitionV1::new(
        "core-faction".to_owned(),
        "sxb.index.faction.core".to_owned(),
        IndexKindV1::FactionReadOnly,
        vec![IndexComponentV1::new("equity:a".to_owned(), 1_000_000)?],
    )?;
    assert!(!faction.is_tradable_product());
    match faction.calculate_level(&[]) {
        Err(error) => assert_eq!(
            error.code(),
            sxb_products::ProductErrorCode::ComponentMismatch
        ),
        Ok(_) => return Err("missing component price must be rejected".into()),
    }
    assert!(IndexDefinitionV1::new(
        "bad-index".to_owned(),
        "sxb.index.bad".to_owned(),
        IndexKindV1::Industry,
        vec![IndexComponentV1::new("equity:a".to_owned(), 500_000)?],
    )
    .is_err());
    Ok(())
}

#[test]
fn product_catalog_round_trips_and_rejects_noncanonical_or_tampered_state(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = CommodityListingPolicyV1::current_default()?;
    let mut registry = CommodityRegistryV1::new(policy, venue()?);
    let ore = key("vanilla", "ore")?;
    registry.observe(observation(ore, 30, 30, 20, 1, 1, 100)?)?;
    let index = IndexDefinitionV1::new(
        "market-composite".to_owned(),
        "sxb.index.composite".to_owned(),
        IndexKindV1::Composite,
        vec![IndexComponentV1::new("equity:a".to_owned(), 1_000_000)?],
    )?;
    let catalog = ProductCatalogV1::new(registry, vec![index])?;
    let encoded = encode_product_catalog(&catalog)?;
    let decoded = decode_product_catalog(&encoded)?;
    assert_eq!(decoded.catalog(), &catalog);
    assert_eq!(decoded.state_hash().len(), 64);

    let mut tampered = serde_json::from_str::<serde_json::Value>(&encoded)?;
    tampered["stateHash"] = serde_json::Value::String("0".repeat(64));
    assert!(decode_product_catalog(&serde_json::to_string(&tampered)?).is_err());

    let noncanonical = format!("{encoded}\n");
    assert!(decode_product_catalog(&noncanonical).is_err());
    Ok(())
}

#[test]
fn catalog_observations_accumulate_first_day_and_active_days_once_per_game_day(
) -> Result<(), Box<dyn std::error::Error>> {
    let policy = CommodityListingPolicyV1::current_default()?;
    let venue = venue()?;
    let ore = key("mod", "ore")?;
    let mut catalog = ProductCatalogV1::from_catalog_observations(policy, venue, &[])?;
    for day in 0_u64..30 {
        let observation = CommodityCatalogObservationV1::new(
            ore.clone(),
            day,
            1,
            1,
            100,
            true,
            true,
            true,
            false,
            false,
            false,
            false,
        )?;
        catalog = catalog.with_catalog_observations(std::slice::from_ref(&observation))?;
        if day == 0 {
            catalog = catalog.with_catalog_observations(std::slice::from_ref(&observation))?;
        }
    }
    let record = catalog
        .registry()
        .record(&ore)
        .ok_or("catalog record is missing")?;
    assert_eq!(record.first_seen_game_day(), 0);
    assert_eq!(record.last_evaluated_game_day(), 29);
    assert_eq!(record.active_trade_game_days(), 30);
    assert_eq!(record.state(), CommodityListingStateV1::Listed);

    let missing = catalog.with_source_missing(std::slice::from_ref(&ore), 30)?;
    let missing_record = missing
        .registry()
        .record(&ore)
        .ok_or("source-missing record is missing")?;
    assert_eq!(missing_record.state(), CommodityListingStateV1::Suspended);
    assert_eq!(missing_record.first_seen_game_day(), 0);
    assert_eq!(missing_record.active_trade_game_days(), 30);
    Ok(())
}

#[test]
fn legacy_catalog_schema_migrates_to_v2_without_accepting_tampering(
) -> Result<(), Box<dyn std::error::Error>> {
    let legacy = concat!(
        "{\"schemaVersion\":1,\"jsonSchemaVersion\":1,",
        "\"policy\":{\"policyId\":\"commodity-listing-v1\",",
        "\"minimumHistoryGameDays\":30,\"minimumActiveTradeDays\":20,",
        "\"minimumProductionMarkets\":1,\"minimumDemandMarkets\":1,",
        "\"minimumEconomicScale\":1},",
        "\"venue\":{\"venueId\":\"sector-bourse\",\"jurisdictionId\":\"core\",",
        "\"prohibitedCommodities\":[],",
        "\"policyHash\":\"3ac65ebc735098c8d2a2a1755a1b5b18f1058568831a883e5b123aa5f15778e5\"},",
        "\"commodities\":[],\"indices\":[],",
        "\"stateHash\":\"73d4e62acb13c8b313158890c8cee2ebfd993a74a951d07ceb874af11baf51cc\"}"
    );
    let migrated = decode_product_catalog(legacy)?;
    assert_eq!(migrated.schema_version(), 2);
    let encoded = encode_product_catalog(migrated.catalog())?;
    assert!(encoded.contains("\"schemaVersion\":2"));
    assert!(encoded.contains("\"jsonSchemaVersion\":2"));
    assert_ne!(legacy, encoded);

    let tampered = legacy.replace(
        "\"minimumHistoryGameDays\":30",
        "\"minimumHistoryGameDays\":31",
    );
    assert!(decode_product_catalog(&tampered).is_err());
    Ok(())
}
