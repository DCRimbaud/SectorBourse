//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-corporate/tests/corporate_owner_scale.rs
//! Crate：sxb-corporate
//!
//! 职责：
//!   构造基准规模与超过旧 10,000 状态边界的公司快照，验证 Corporate owner part 的排序、去重、引用闭包和性能 smoke。
//!
//! 边界与不变量：
//!   测试使用离线规范 fixture，不写 StateStore、不访问游戏或 JNI。
//!
//! 已知风险：
//!   smoke 时间只用于明显回归检测，不能替代全规模性能基准或复杂度证明。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
//! Corporate owner part 的规模与引用闭包 smoke 测试。

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::time::{Duration, Instant};
use sxb_corporate::{
    decode_company_lifecycle_snapshot, encode_company_lifecycle_snapshot, CompanyAggregationKindV1,
    CompanyIdentityV1, CompanyLifecycleBlockerV1, CompanyLifecycleEventV1,
    CompanyLifecycleReasonCodeV1, CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility,
    CorporateOwnerPartSetV1, HistoryMaturity, InstrumentLifecycle, MarketExistence,
    ObservationQuality, OwnershipReview,
};
use sxb_settlement::{
    decode_termination_event_snapshot, decode_termination_store_snapshot,
    encode_termination_event_snapshot, encode_termination_store_snapshot,
    CompanyTerminationEventV1, TerminationEventSnapshotV1, TerminationKindV1,
    TerminationStoreSnapshotV1,
};
use sxb_types::{GenerationId, Money, RatePpm};

const SCALE_JSON: &str = include_str!("../../../fixtures/company/corporate-owner-scale-v1.json");
const COMPANY_ID: &str = "d3d2c5b2128e262ad9d68d26341e8023f4e9aa30490ab09675a5fd651423c2d5";
const COMPANY_STATE_HASH: &str = "16f5b53c31e50f7d7e92654587361a162dcf8e5f8c4db2d487041e8496225142";
const EVENT_HASH: &str = "f0403c7dd0c4d777919f46fde3bcc2e07766468a4ed28fce97b6aff3c3c2af59";
const FEE_POLICY_HASH: &str = "ff27449957edadf34cf24f60f916299e179824889aee3d43067139f28b76983c";
const MAX_SMOKE_DURATION: Duration = Duration::from_secs(10);

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ScaleFixture {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    companies_json: String,
    termination_events_json: String,
    termination_store_json: String,
    company_states: usize,
    termination_events: usize,
    settlement_entries: usize,
    distinct_accounts: usize,
}

fn decode_fixture() -> Result<
    (
        ScaleFixture,
        CompanyLifecycleSnapshotV1,
        TerminationEventSnapshotV1,
        TerminationStoreSnapshotV1,
    ),
    Box<dyn std::error::Error>,
> {
    let document: ScaleFixture = serde_json::from_str(SCALE_JSON)?;
    let companies = decode_company_lifecycle_snapshot(&document.companies_json)?;
    let events = decode_termination_event_snapshot(&document.termination_events_json)?;
    let store = decode_termination_store_snapshot(&document.termination_store_json)?;
    Ok((document, companies, events, store))
}

#[test]
fn hundred_company_owner_parts_are_canonical_fast_and_reference_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let started = Instant::now();
    let (document, companies, events, store) = decode_fixture()?;
    assert_eq!(document.schema_version, 1);
    assert_eq!(document.canonical_encoding_version, 1);
    assert_eq!(document.generation_id, "0000000001");
    assert_eq!(companies.states().len(), 100);
    assert_eq!(events.events().len(), 50);
    assert_eq!(store.settlement_entries().len(), 100);
    assert_eq!(document.company_states, companies.states().len());
    assert_eq!(document.termination_events, events.events().len());
    assert_eq!(
        document.settlement_entries,
        store.settlement_entries().len()
    );
    let legacy_metadata: serde_json::Value = serde_json::from_str(&document.companies_json)?;
    let legacy_hash = legacy_metadata["state_hash"]
        .as_str()
        .ok_or("legacy snapshot hash is missing")?;
    let migrated_expected = document
        .companies_json
        .replacen(
            "\"canonical_encoding_version\":1",
            "\"canonical_encoding_version\":2",
            1,
        )
        .replacen(legacy_hash, companies.state_hash(), 1);
    assert_eq!(
        encode_company_lifecycle_snapshot(&companies)?,
        migrated_expected
    );
    assert_eq!(
        encode_termination_event_snapshot(&events)?,
        document.termination_events_json
    );
    assert_eq!(
        encode_termination_store_snapshot(&store)?,
        document.termination_store_json
    );
    assert_eq!(serde_json::to_string(&document)?, SCALE_JSON);

    assert!(companies
        .states()
        .windows(2)
        .all(|pair| pair[0].identity().company_id() < pair[1].identity().company_id()));
    assert!(events
        .events()
        .windows(2)
        .all(|pair| pair[0].event_id() < pair[1].event_id()));
    assert!(store
        .settlement_entries()
        .windows(2)
        .all(|pair| pair[0].command().idempotency_key() < pair[1].command().idempotency_key()));
    assert_eq!(
        store
            .settlement_entries()
            .iter()
            .map(|entry| entry.command().account_id())
            .collect::<BTreeSet<_>>()
            .len(),
        document.distinct_accounts
    );
    assert!(document.distinct_accounts >= 50);

    let generation = GenerationId::parse(&document.generation_id)?;
    let set = CorporateOwnerPartSetV1::new(generation, &companies, &events, &store)?;
    let parts = set.to_state_store_parts();
    let decoded = CorporateOwnerPartSetV1::from_state_store(generation, &parts)?;
    assert_eq!(decoded, set);
    let elapsed = started.elapsed();
    let input_bytes = document.companies_json.len()
        + document.termination_events_json.len()
        + document.termination_store_json.len();
    println!(
        "scale smoke: states={} events={} entries={} accounts={} input_bytes={} fixture_bytes={} elapsed={:?}",
        companies.states().len(),
        events.events().len(),
        store.settlement_entries().len(),
        document.distinct_accounts,
        input_bytes,
        SCALE_JSON.len(),
        elapsed
    );
    assert!(
        elapsed <= MAX_SMOKE_DURATION,
        "scale smoke exceeded {MAX_SMOKE_DURATION:?}: {elapsed:?}"
    );
    Ok(())
}

#[test]
fn company_owner_part_accepts_more_than_legacy_ten_thousand_states(
) -> Result<(), Box<dyn std::error::Error>> {
    const STATE_COUNT: usize = 10_001;
    let mut states = Vec::with_capacity(STATE_COUNT);
    for index in 0..STATE_COUNT {
        states.push(company_state(
            format!("faction-scale-{index:05}"),
            "sector-scale".to_owned(),
            format!("company.scale.{index:05}"),
            format!("market-scale-{index:05}"),
            2,
            InstrumentLifecycle::Active,
            Vec::new(),
        )?);
    }
    let companies = CompanyLifecycleSnapshotV1::new(states, Vec::new(), Vec::new(), -1)?;
    assert_eq!(companies.states().len(), STATE_COUNT);
    let generation = GenerationId::parse("0000000001")?;
    let events = TerminationEventSnapshotV1::new(Vec::new())?;
    let store = TerminationStoreSnapshotV1::empty()?;
    let set = CorporateOwnerPartSetV1::new(generation, &companies, &events, &store)?;
    assert_eq!(
        CorporateOwnerPartSetV1::from_state_store(generation, &set.to_state_store_parts())?,
        set
    );
    Ok(())
}

#[test]
fn history_closure_handles_two_hundred_states_and_one_hundred_events(
) -> Result<(), Box<dyn std::error::Error>> {
    let started = Instant::now();
    let mut before_states = Vec::with_capacity(100);
    let mut after_states = Vec::with_capacity(100);
    let mut lifecycle_events = Vec::with_capacity(100);
    for index in 0..100 {
        let suffix = format!("{index:03}");
        let before = company_state(
            if index == 0 {
                "faction-dynamic".to_owned()
            } else {
                format!("faction-history-{suffix}")
            },
            if index == 0 {
                "sector-dynamic".to_owned()
            } else {
                format!("sector-history-{suffix}")
            },
            if index == 0 {
                "company.dynamic".to_owned()
            } else {
                format!("company.history.{suffix}")
            },
            if index == 0 {
                "market-dynamic".to_owned()
            } else {
                format!("market-history-{suffix}")
            },
            2,
            InstrumentLifecycle::DelistPending,
            Vec::new(),
        )?;
        if index == 0 {
            assert_eq!(before.identity().company_id(), COMPANY_ID);
            assert_eq!(before.state_hash(), COMPANY_STATE_HASH);
        }
        let after = company_state(
            before.identity().faction_id().to_owned(),
            before.identity().normalized_sector().to_owned(),
            before.identity().display_name_key().to_owned(),
            before.market_observations()[0].market_id().to_owned(),
            3,
            InstrumentLifecycle::Settled,
            vec![CompanyLifecycleBlockerV1::Settled],
        )?;
        lifecycle_events.push(CompanyLifecycleEventV1::new(
            format!("company-history-{suffix}"),
            format!("company-history-key-{suffix}"),
            before.identity().company_id().to_owned(),
            Some(before.clone()),
            after.clone(),
            12,
            "f".repeat(64),
            CompanyLifecycleReasonCodeV1::InstrumentSettled,
            "e".repeat(64),
        )?);
        before_states.push(before);
        after_states.push(after);
    }
    let companies =
        CompanyLifecycleSnapshotV1::new(after_states, lifecycle_events, Vec::new(), -1)?;
    assert_eq!(companies.states().len(), 100);
    assert_eq!(companies.events().len(), 100);

    let mut termination_events = Vec::with_capacity(50);
    for state in before_states.iter().take(50) {
        let index = termination_events.len();
        let event_id = if index == 0 {
            "termination-a".to_owned()
        } else {
            format!("termination-history-{index:03}")
        };
        let key = if index == 0 {
            "termination-a-key".to_owned()
        } else {
            format!("termination-history-key-{index:03}")
        };
        let event = termination_event(
            &event_id,
            &key,
            state,
            if index == 0 { 10 } else { 12 },
            if index == 0 {
                Money::from_minor_units(100_000)
            } else {
                Money::from_minor_units(10_000)
            },
        )?;
        if index == 0 {
            assert_eq!(event.event_hash(), EVENT_HASH);
        }
        termination_events.push(event);
    }
    let termination_events = TerminationEventSnapshotV1::new(termination_events)?;
    let (_, _, _, store) = decode_fixture()?;
    let generation = GenerationId::parse("0000000001")?;
    let set = CorporateOwnerPartSetV1::new(generation, &companies, &termination_events, &store)?;
    assert_eq!(
        CorporateOwnerPartSetV1::from_state_store(generation, &set.to_state_store_parts())?,
        set
    );
    let elapsed = started.elapsed();
    println!(
        "history smoke: current_states=100 lifecycle_events=100 historical_states=100 termination_events=50 settlement_entries={} elapsed={:?}",
        store.settlement_entries().len(),
        elapsed
    );
    assert!(
        elapsed <= MAX_SMOKE_DURATION,
        "history smoke exceeded {MAX_SMOKE_DURATION:?}: {elapsed:?}"
    );
    Ok(())
}

fn company_state(
    faction_id: String,
    sector: String,
    display_name_key: String,
    market_id: String,
    lifecycle_version: u64,
    lifecycle: InstrumentLifecycle,
    blockers: Vec<CompanyLifecycleBlockerV1>,
) -> Result<CompanyLifecycleStateV1, Box<dyn std::error::Error>> {
    let identity = CompanyIdentityV1::new(
        CompanyAggregationKindV1::FactionSectorConsortium,
        faction_id.clone(),
        sector.clone(),
        None,
        0,
        display_name_key,
    )?;
    let market_instance_id = if market_id == "market-dynamic" {
        "market-instance-dynamic".to_owned()
    } else {
        format!("{market_id}-instance")
    };
    let observation = CompanyMarketObservationV1::new(
        market_id.clone(),
        market_instance_id,
        "a".repeat(64),
        Some(faction_id),
        CompanyMarketOwnership::Npc,
        CompanyMarketVisibility::Visible,
        sector,
        true,
        RatePpm::from_unit_interval(1_000_000)?,
        100,
        100,
        true,
        true,
        0,
        false,
    )?;
    Ok(CompanyLifecycleStateV1::new(
        identity,
        MarketExistence::Present,
        ObservationQuality::Valid,
        HistoryMaturity::Mature,
        OwnershipReview::None,
        lifecycle,
        false,
        lifecycle_version,
        2,
        2,
        0,
        0,
        0,
        0,
        10,
        Some("b".repeat(64)),
        "c".repeat(64),
        "d".repeat(64),
        RatePpm::from_unit_interval(1_000_000)?,
        100,
        100,
        vec![market_id],
        vec![observation],
        Vec::new(),
        blockers,
        "e".repeat(64),
    )?)
}

fn termination_event(
    event_id: &str,
    idempotency_key: &str,
    state: &CompanyLifecycleStateV1,
    game_day: u64,
    fee: Money,
) -> Result<CompanyTerminationEventV1, Box<dyn std::error::Error>> {
    let unsigned = CompanyTerminationEventV1::new(
        event_id.to_owned(),
        idempotency_key.to_owned(),
        state.identity().company_id().to_owned(),
        "equity:a".to_owned(),
        TerminationKindV1::StockDelist,
        game_day,
        state.state_hash().to_owned(),
        "1".repeat(64),
        FEE_POLICY_HASH.to_owned(),
        fee,
        "0".repeat(64),
    )?;
    let event_hash = unsigned.recompute_event_hash()?;
    Ok(CompanyTerminationEventV1::new(
        unsigned.event_id().to_owned(),
        unsigned.idempotency_key().to_owned(),
        unsigned.company_id().to_owned(),
        unsigned.instrument_id().to_owned(),
        unsigned.kind(),
        unsigned.game_day(),
        unsigned.company_state_hash().to_owned(),
        unsigned.source_evidence_hash().to_owned(),
        unsigned.fee_policy_hash().to_owned(),
        unsigned.termination_fee(),
        event_hash,
    )?)
}
