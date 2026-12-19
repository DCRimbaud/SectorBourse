//! 共享 Java-fixture constructors 用于 sxb-market 单位测试。

use crate::{ImpactState, LiquidityDayState, LiquiditySnapshot};
use sxb_types::{Price, Quantity, RateBps, RatePpm};

const IMPACT_FIXTURE: &str = include_str!("../../../fixtures/market/impact-state-v1.properties");
const SNAPSHOT_FIXTURE: &str =
    include_str!("../../../fixtures/market/liquidity-snapshot-v1.properties");
const DAY_FIXTURE: &str =
    include_str!("../../../fixtures/market/liquidity-day-state-v1.properties");

fn value<'a>(fixture: &'a str, key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
    fixture
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing fixture key {key}").into())
}

fn quantities(fixture: &str, key: &str) -> Result<Vec<Quantity>, Box<dyn std::error::Error>> {
    value(fixture, key)?
        .split(',')
        .map(|part| Ok(Quantity::from_units(part.parse()?)?))
        .collect()
}

pub(crate) fn base_impact() -> Result<ImpactState, Box<dyn std::error::Error>> {
    Ok(ImpactState::new(
        value(IMPACT_FIXTURE, "baseSchemaVersion")?.parse()?,
        value(IMPACT_FIXTURE, "baseCanonicalEncodingVersion")?.parse()?,
        value(IMPACT_FIXTURE, "baseInstrumentId")?.to_owned(),
        RateBps::from_minor_units(value(IMPACT_FIXTURE, "basePermanentImpact")?.parse()?)?,
        RateBps::from_minor_units(value(IMPACT_FIXTURE, "basePermanentImpactCapBps")?.parse()?)?,
        RateBps::from_minor_units(value(IMPACT_FIXTURE, "baseInventoryPressureBps")?.parse()?)?,
        RateBps::from_minor_units(value(IMPACT_FIXTURE, "baseInventoryPressureCapBps")?.parse()?)?,
        None,
        None,
        value(IMPACT_FIXTURE, "baseLastDecayTick")?.parse()?,
        value(IMPACT_FIXTURE, "baseLastFillSeq")?.parse()?,
        value(IMPACT_FIXTURE, "baseMathAlgorithmVersion")?.to_owned(),
        value(IMPACT_FIXTURE, "baseStateVersion")?.parse()?,
    )?)
}

pub(crate) fn base_snapshot() -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
    Ok(LiquiditySnapshot::new(
        value(SNAPSHOT_FIXTURE, "SchemaVersion")?.parse()?,
        value(SNAPSHOT_FIXTURE, "CanonicalEncodingVersion")?.parse()?,
        value(SNAPSHOT_FIXTURE, "InstrumentId")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "Tick")?.parse()?,
        value(SNAPSHOT_FIXTURE, "DayId")?.parse()?,
        value(SNAPSHOT_FIXTURE, "GenerationId")?.to_owned(),
        Price::from_raw(value(SNAPSHOT_FIXTURE, "CleanMark")?.parse()?)?,
        Price::from_raw(value(SNAPSHOT_FIXTURE, "Bid")?.parse()?)?,
        Price::from_raw(value(SNAPSHOT_FIXTURE, "Ask")?.parse()?)?,
        RateBps::from_minor_units(value(SNAPSHOT_FIXTURE, "SpreadBps")?.parse()?)?,
        RateBps::from_minor_units(value(SNAPSHOT_FIXTURE, "EffectiveSpreadBps")?.parse()?)?,
        Quantity::from_units(value(SNAPSHOT_FIXTURE, "LotSizeUnits")?.parse()?)?,
        Quantity::from_units(value(SNAPSHOT_FIXTURE, "BaseVolumeAtOpen")?.parse()?)?,
        Quantity::from_units(value(SNAPSHOT_FIXTURE, "TickBudget")?.parse()?)?,
        Quantity::from_units(value(SNAPSHOT_FIXTURE, "DailyPlayerBudget")?.parse()?)?,
        Quantity::from_units(value(SNAPSHOT_FIXTURE, "DailyPlayerConsumed")?.parse()?)?,
        RateBps::from_minor_units(value(SNAPSHOT_FIXTURE, "PermanentImpact")?.parse()?)?,
        RateBps::from_minor_units(value(SNAPSHOT_FIXTURE, "TemporaryImpactCapBps")?.parse()?)?,
        RateBps::from_minor_units(value(SNAPSHOT_FIXTURE, "PermanentImpactCapBps")?.parse()?)?,
        RateBps::from_minor_units(value(SNAPSHOT_FIXTURE, "InventoryPressureBps")?.parse()?)?,
        RateBps::from_minor_units(value(SNAPSHOT_FIXTURE, "InventoryPressureCapBps")?.parse()?)?,
        value(SNAPSHOT_FIXTURE, "ImpactStateVersion")?.parse()?,
        value(SNAPSHOT_FIXTURE, "ImpactStateHash")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "LiquidityPolicyVersion")?.parse()?,
        value(SNAPSHOT_FIXTURE, "LiquidityPolicyHash")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "MarketBaseSnapshotHash")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "ParticipantOpenInputId")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "ParticipantOpenInputHash")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "ParticipantLiquidityInputId")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "ParticipantLiquidityInputHash")?.to_owned(),
        value(SNAPSHOT_FIXTURE, "StateVersion")?.parse()?,
    )?)
}

pub(crate) fn day_state(day_id: u64) -> Result<LiquidityDayState, Box<dyn std::error::Error>> {
    Ok(LiquidityDayState::new(
        value(DAY_FIXTURE, "SchemaVersion")?.parse()?,
        value(DAY_FIXTURE, "CanonicalEncodingVersion")?.parse()?,
        value(DAY_FIXTURE, "InstrumentId")?.to_owned(),
        day_id,
        value(DAY_FIXTURE, "GenerationId")?.to_owned(),
        value(DAY_FIXTURE, "LiquidityPolicyVersion")?.parse()?,
        value(DAY_FIXTURE, "LiquidityPolicyHash")?.to_owned(),
        value(DAY_FIXTURE, "ParticipantOpenInputId")?.to_owned(),
        value(DAY_FIXTURE, "ParticipantOpenInputHash")?.to_owned(),
        Quantity::from_units(value(DAY_FIXTURE, "BaseVolumeAtOpen")?.parse()?)?,
        value(DAY_FIXTURE, "TicksPerDay")?.parse()?,
        value(DAY_FIXTURE, "TickAllocationPolicyVersion")?.parse()?,
        value(DAY_FIXTURE, "TickAllocationPolicyHash")?.to_owned(),
        quantities(DAY_FIXTURE, "TickCumulativeBudget")?,
        quantities(DAY_FIXTURE, "TickBudget")?,
        value(DAY_FIXTURE, "TickAllocationCurveHash")?.to_owned(),
        RatePpm::from_unit_interval(
            value(DAY_FIXTURE, "EffectivePlayerParticipationPpm")?.parse()?,
        )?,
        Quantity::from_units(value(DAY_FIXTURE, "DailyPlayerBudget")?.parse()?)?,
        Quantity::from_units(value(DAY_FIXTURE, "DailyPlayerConsumed")?.parse()?)?,
        quantities(DAY_FIXTURE, "TickConsumed")?,
        value(DAY_FIXTURE, "TickCursor")?.parse()?,
        value(DAY_FIXTURE, "LastCommittedFillSeq")?.parse()?,
        value(DAY_FIXTURE, "StateVersion")?.parse()?,
    )?)
}
