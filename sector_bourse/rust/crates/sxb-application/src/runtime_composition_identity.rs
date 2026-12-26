//! 核心会话 runtime 组件身份与组合摘要的唯一计算实现。
//!
//! 职责：校验不可变市场状态、策略和配置后，派生固定组件身份并计算单 lane 或多 lane 规范 SHA-256。
//! 边界：只消费完整不可变值，不读取 live handle、游戏 API、文件或其他可变状态。
//! 失败语义：空市场、空组件列表、主工具缺失、策略或市场哈希不一致时返回稳定诊断。
//! 最近修改：2026-12-20。

use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_market::{
    validate_market_lane_state_v1, FillImpactTransitionPolicyV1, FillStagedCommitMarketStateV1,
};
use sxb_orders::OrderReservationPolicyV1;

const RUNTIME_COMPOSITION_DOMAIN_V1: &str = "SECTOR_BOURSE_SESSION_RUNTIME_COMPOSITION_V1";
const RUNTIME_COMPOSITION_MULTI_DOMAIN_V1: &str =
    "SECTOR_BOURSE_SESSION_RUNTIME_COMPOSITION_MULTI_V1";
const MARKET_CONFIGURATION_DOMAIN_V1: &str = "SECTOR_BOURSE_MARKET_RUNTIME_CONFIGURATION_V1";
const MARKET_CONFIGURATION_SCHEMA_VERSION: u32 = 1;

/// 核心会话 runtime 的稳定组件顺序。
pub const RUNTIME_COMPONENT_NAMES_V1: [&str; 12] = [
    "LEDGER",
    "LEDGER_STAGING",
    "ACCOUNT_READ_MODEL",
    "POSITION_LOTS",
    "CASH_ORDERS",
    "FILL_COMMITS",
    "MARKET_QUOTES",
    "EXECUTION_PLANNER",
    "TRADING_APPLICATION",
    "COMPANY_LIFECYCLE",
    "TERMINATION_COMPANY_LIFECYCLE",
    "TERMINATION_EVIDENCE",
];

/// runtime 组合身份计算失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RuntimeCompositionErrorV1 {
    /// 字段、集合或跨对象身份不满足规范。
    InvalidInput,
    /// 声明的策略、配置或市场哈希与重建结果不一致。
    HashMismatch,
}

impl RuntimeCompositionErrorV1 {
    /// 返回跨调用稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-RUNTIME-COMPOSITION-INPUT",
            Self::HashMismatch => "SXB-RUNTIME-COMPOSITION-HASH",
        }
    }
}

impl Display for RuntimeCompositionErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.diagnostic_code())
    }
}

impl Error for RuntimeCompositionErrorV1 {}

/// 带规范哈希校验的市场运行时配置。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketRuntimeConfigurationV1 {
    primary_instrument_id: String,
    multi_instrument_enabled: bool,
    maximum_instrument_count: u32,
    synchronized_clock_required: bool,
    dynamic_instrument_registration_enabled: bool,
    configuration_hash: String,
}

impl MarketRuntimeConfigurationV1 {
    /// 由完整字段创建配置并派生规范哈希。
    pub fn new(
        primary_instrument_id: String,
        multi_instrument_enabled: bool,
        maximum_instrument_count: u32,
        synchronized_clock_required: bool,
        dynamic_instrument_registration_enabled: bool,
    ) -> Result<Self, RuntimeCompositionErrorV1> {
        require_identifier(&primary_instrument_id, 128)?;
        let mut configuration = Self {
            primary_instrument_id,
            multi_instrument_enabled,
            maximum_instrument_count,
            synchronized_clock_required,
            dynamic_instrument_registration_enabled,
            configuration_hash: String::new(),
        };
        configuration.configuration_hash = configuration.compute_hash()?;
        Ok(configuration)
    }

    /// 由完整字段和声明哈希创建配置，并拒绝任何字段与哈希不一致。
    #[allow(clippy::too_many_arguments)]
    pub fn with_declared_hash(
        primary_instrument_id: String,
        multi_instrument_enabled: bool,
        maximum_instrument_count: u32,
        synchronized_clock_required: bool,
        dynamic_instrument_registration_enabled: bool,
        configuration_hash: String,
    ) -> Result<Self, RuntimeCompositionErrorV1> {
        require_hash_reference(&configuration_hash)?;
        let mut configuration = Self::new(
            primary_instrument_id,
            multi_instrument_enabled,
            maximum_instrument_count,
            synchronized_clock_required,
            dynamic_instrument_registration_enabled,
        )?;
        if configuration.configuration_hash != configuration_hash {
            return Err(RuntimeCompositionErrorV1::HashMismatch);
        }
        configuration.configuration_hash = configuration_hash;
        Ok(configuration)
    }

    /// 返回主工具身份。
    #[must_use]
    pub fn primary_instrument_id(&self) -> &str {
        &self.primary_instrument_id
    }

    /// 返回多工具开关。
    #[must_use]
    pub const fn multi_instrument_enabled(&self) -> bool {
        self.multi_instrument_enabled
    }

    /// 返回配置的最大工具数量；`0` 表示无业务上限。
    #[must_use]
    pub const fn maximum_instrument_count(&self) -> u32 {
        self.maximum_instrument_count
    }

    /// 返回同步时钟要求。
    #[must_use]
    pub const fn synchronized_clock_required(&self) -> bool {
        self.synchronized_clock_required
    }

    /// 返回动态注册开关。
    #[must_use]
    pub const fn dynamic_instrument_registration_enabled(&self) -> bool {
        self.dynamic_instrument_registration_enabled
    }

    /// 返回规范配置哈希。
    #[must_use]
    pub fn configuration_hash(&self) -> &str {
        &self.configuration_hash
    }

    fn compute_hash(&self) -> Result<String, RuntimeCompositionErrorV1> {
        let mut writer =
            CanonicalWriter::new(MARKET_CONFIGURATION_DOMAIN_V1).map_err(map_canonical)?;
        for value in [
            MARKET_CONFIGURATION_SCHEMA_VERSION.to_string(),
            self.primary_instrument_id.clone(),
            self.multi_instrument_enabled.to_string(),
            self.maximum_instrument_count.to_string(),
            self.synchronized_clock_required.to_string(),
            self.dynamic_instrument_registration_enabled.to_string(),
        ] {
            append_text(&mut writer, &value)?;
        }
        Ok(writer.finish_hex())
    }
}

/// 经完整重建、哈希和跨组件校验后的单个市场 lane。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeCompositionMarketV1 {
    state: FillStagedCommitMarketStateV1,
    participant_context_hash: Option<String>,
}

impl RuntimeCompositionMarketV1 {
    /// 校验完整市场状态和可选参与者上下文哈希。
    pub fn new(
        state: FillStagedCommitMarketStateV1,
        participant_context_hash: Option<String>,
    ) -> Result<Self, RuntimeCompositionErrorV1> {
        validate_market_lane_state_v1(&state)
            .map_err(|_| RuntimeCompositionErrorV1::HashMismatch)?;
        let state_context_hash = state.participant_context_hash().map(str::to_owned);
        if let (Some(state_hash), Some(explicit_hash)) = (
            state_context_hash.as_deref(),
            participant_context_hash.as_deref(),
        ) {
            if state_hash != explicit_hash {
                return Err(RuntimeCompositionErrorV1::HashMismatch);
            }
        }
        let participant_context_hash = participant_context_hash.or(state_context_hash);
        if let Some(hash) = &participant_context_hash {
            require_hash_reference(hash)?;
        }
        Ok(Self {
            state,
            participant_context_hash,
        })
    }

    /// 返回完整市场状态。
    #[must_use]
    pub const fn state(&self) -> &FillStagedCommitMarketStateV1 {
        &self.state
    }

    /// 返回可选参与者上下文哈希。
    #[must_use]
    pub fn participant_context_hash(&self) -> Option<&str> {
        self.participant_context_hash.as_deref()
    }
}

/// 一个已由 Rust 派生的 runtime 组件身份。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeComponentIdentityV1 {
    /// 稳定组件枚举名。
    pub component_name: String,
    /// 由 runtime 身份与组件名派生的子标识。
    pub component_id: String,
}

/// 完整 runtime 组件身份与组合摘要。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeCompositionIdentityV1 {
    /// 按固定组件顺序排列的身份集合。
    pub components: Vec<RuntimeComponentIdentityV1>,
    /// 单 lane 或多 lane 规范组合摘要。
    pub composition_hash: String,
}

/// 从完整初始市场、策略与配置派生组件身份和组合摘要。
pub fn derive_runtime_identity_v1(
    runtime_id: &str,
    generation_id: &str,
    markets: &BTreeMap<String, RuntimeCompositionMarketV1>,
    impact_policy: &FillImpactTransitionPolicyV1,
    reservation_policy: &OrderReservationPolicyV1,
    configuration: &MarketRuntimeConfigurationV1,
) -> Result<RuntimeCompositionIdentityV1, RuntimeCompositionErrorV1> {
    validate_runtime_fields(runtime_id, generation_id)?;
    validate_markets(generation_id, markets, impact_policy)?;
    validate_configuration(markets, configuration)?;

    let mut components = Vec::with_capacity(RUNTIME_COMPONENT_NAMES_V1.len());
    let mut component_ids = Vec::with_capacity(RUNTIME_COMPONENT_NAMES_V1.len());
    for component_name in RUNTIME_COMPONENT_NAMES_V1 {
        let component_id = format!("{runtime_id}/{component_name}");
        require_identifier(&component_id, 192)?;
        components.push(RuntimeComponentIdentityV1 {
            component_name: component_name.to_owned(),
            component_id: component_id.clone(),
        });
        component_ids.push(component_id);
    }
    let composition_hash = composition_hash_v1(
        runtime_id,
        generation_id,
        markets,
        impact_policy,
        reservation_policy,
        Some(configuration),
        &component_ids,
    )?;
    Ok(RuntimeCompositionIdentityV1 {
        components,
        composition_hash,
    })
}

/// 从恢复组合的完整初始 lane 与显式组件列表派生组合摘要。
#[allow(clippy::too_many_arguments)]
pub fn recovered_portfolio_composition_hash_v1(
    runtime_id: &str,
    generation_id: &str,
    primary_instrument_id: &str,
    markets: &BTreeMap<String, RuntimeCompositionMarketV1>,
    impact_policy: &FillImpactTransitionPolicyV1,
    reservation_policy: &OrderReservationPolicyV1,
    component_ids: &[String],
) -> Result<String, RuntimeCompositionErrorV1> {
    validate_runtime_fields(runtime_id, generation_id)?;
    require_identifier(primary_instrument_id, 128)?;
    validate_markets(generation_id, markets, impact_policy)?;
    validate_component_ids(component_ids)?;
    if !markets.contains_key(primary_instrument_id) {
        return Err(RuntimeCompositionErrorV1::InvalidInput);
    }
    let instrument_count =
        u32::try_from(markets.len()).map_err(|_| RuntimeCompositionErrorV1::InvalidInput)?;
    let configuration = MarketRuntimeConfigurationV1::new(
        primary_instrument_id.to_owned(),
        true,
        instrument_count.max(1),
        true,
        false,
    )?;
    composition_hash_v1(
        runtime_id,
        generation_id,
        markets,
        impact_policy,
        reservation_policy,
        Some(&configuration),
        component_ids,
    )
}

#[allow(clippy::too_many_arguments)]
fn composition_hash_v1(
    runtime_id: &str,
    generation_id: &str,
    markets: &BTreeMap<String, RuntimeCompositionMarketV1>,
    impact_policy: &FillImpactTransitionPolicyV1,
    reservation_policy: &OrderReservationPolicyV1,
    configuration: Option<&MarketRuntimeConfigurationV1>,
    component_ids: &[String],
) -> Result<String, RuntimeCompositionErrorV1> {
    let multi_lane = markets.len() > 1;
    let mut writer = CanonicalWriter::new(if multi_lane {
        RUNTIME_COMPOSITION_MULTI_DOMAIN_V1
    } else {
        RUNTIME_COMPOSITION_DOMAIN_V1
    })
    .map_err(map_canonical)?;

    for value in [
        runtime_id,
        generation_id,
        impact_policy.policy_hash(),
        reservation_policy.policy_hash(),
    ] {
        append_text(&mut writer, value)?;
    }
    if multi_lane {
        let configuration = configuration.ok_or(RuntimeCompositionErrorV1::InvalidInput)?;
        append_text(&mut writer, configuration.configuration_hash())?;
        append_text(&mut writer, &markets.len().to_string())?;
        for (instrument_id, market) in markets {
            append_text(&mut writer, instrument_id)?;
            append_market(&mut writer, market)?;
        }
    } else {
        let (_, market) = markets
            .iter()
            .next()
            .ok_or(RuntimeCompositionErrorV1::InvalidInput)?;
        append_market(&mut writer, market)?;
    }
    for component_id in component_ids {
        append_text(&mut writer, component_id)?;
    }
    Ok(writer.finish_hex())
}

fn append_market(
    writer: &mut CanonicalWriter,
    market: &RuntimeCompositionMarketV1,
) -> Result<(), RuntimeCompositionErrorV1> {
    let state = market.state();
    for value in [
        state.snapshot().snapshot_hash(),
        state.day_state().liquidity_day_state_hash(),
        state.impact_state().impact_state_hash(),
        &state.executable_price().raw().to_string(),
        state.instrument_status().persisted_name(),
        state.availability().persisted_name(),
    ] {
        append_text(writer, value)?;
    }
    if let Some(context_hash) = market.participant_context_hash() {
        append_text(writer, context_hash)?;
    }
    Ok(())
}

fn validate_runtime_fields(
    runtime_id: &str,
    generation_id: &str,
) -> Result<(), RuntimeCompositionErrorV1> {
    require_identifier(runtime_id, 128)?;
    if generation_id.len() != 10 || !generation_id.bytes().all(|byte| byte.is_ascii_digit()) {
        return Err(RuntimeCompositionErrorV1::InvalidInput);
    }
    Ok(())
}

fn validate_markets(
    generation_id: &str,
    markets: &BTreeMap<String, RuntimeCompositionMarketV1>,
    impact_policy: &FillImpactTransitionPolicyV1,
) -> Result<(), RuntimeCompositionErrorV1> {
    if markets.is_empty() {
        return Err(RuntimeCompositionErrorV1::InvalidInput);
    }
    for (instrument_id, market) in markets {
        require_identifier(instrument_id, 128)?;
        let snapshot = market.state().snapshot();
        if instrument_id != snapshot.instrument_id()
            || snapshot.generation_id() != generation_id
            || market.state().day_state().generation_id() != generation_id
            || market.state().impact_state().math_algorithm_version()
                != impact_policy.math_algorithm_version()
        {
            return Err(RuntimeCompositionErrorV1::InvalidInput);
        }
    }
    Ok(())
}

fn validate_configuration(
    markets: &BTreeMap<String, RuntimeCompositionMarketV1>,
    configuration: &MarketRuntimeConfigurationV1,
) -> Result<(), RuntimeCompositionErrorV1> {
    if !markets.contains_key(configuration.primary_instrument_id())
        || (!configuration.multi_instrument_enabled() && markets.len() != 1)
    {
        return Err(RuntimeCompositionErrorV1::InvalidInput);
    }
    let within_configured_limit = configuration.maximum_instrument_count() == 0
        || u64::try_from(markets.len()).map_err(|_| RuntimeCompositionErrorV1::InvalidInput)?
            <= u64::from(configuration.maximum_instrument_count());
    if !within_configured_limit {
        return Err(RuntimeCompositionErrorV1::InvalidInput);
    }
    Ok(())
}

fn validate_component_ids(component_ids: &[String]) -> Result<(), RuntimeCompositionErrorV1> {
    if component_ids.is_empty() {
        return Err(RuntimeCompositionErrorV1::InvalidInput);
    }
    let mut unique = BTreeSet::new();
    for component_id in component_ids {
        require_identifier(component_id, 192)?;
        if !unique.insert(component_id.as_str()) {
            return Err(RuntimeCompositionErrorV1::InvalidInput);
        }
    }
    Ok(())
}

fn require_identifier(value: &str, maximum: usize) -> Result<(), RuntimeCompositionErrorV1> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(RuntimeCompositionErrorV1::InvalidInput);
    }
    Ok(())
}

fn require_hash_reference(value: &str) -> Result<(), RuntimeCompositionErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(RuntimeCompositionErrorV1::HashMismatch);
    }
    Ok(())
}

fn append_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), RuntimeCompositionErrorV1> {
    writer.text(value).map_err(map_canonical)
}

fn map_canonical(_error: sxb_canonical::CanonicalError) -> RuntimeCompositionErrorV1 {
    RuntimeCompositionErrorV1::InvalidInput
}

#[cfg(test)]
mod tests {
    use super::{
        derive_runtime_identity_v1, recovered_portfolio_composition_hash_v1,
        MarketRuntimeConfigurationV1, RuntimeCompositionErrorV1, RuntimeCompositionMarketV1,
        RUNTIME_COMPONENT_NAMES_V1,
    };
    use std::collections::BTreeMap;
    use sxb_market::{
        FillImpactTransitionPolicyV1, FillStagedCommitMarketStateV1, ImpactState,
        InstrumentAvailability, InstrumentStatus, LiquidityDayState, LiquiditySnapshot,
    };
    use sxb_orders::OrderReservationPolicyV1;
    use sxb_types::{Money, Price, Quantity, RateBps, RatePpm};

    const GENERATION: &str = "0000000001";
    const HASH_A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const HASH_B: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const HASH_C: &str = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    const HASH_D: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    const HASH_E: &str = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
    const HASH_F: &str = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    fn state(
        instrument_id: &str,
    ) -> Result<FillStagedCommitMarketStateV1, Box<dyn std::error::Error>> {
        let impact = ImpactState::new(
            1,
            1,
            instrument_id.to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            None,
            None,
            0,
            0,
            "market-math-v1".to_owned(),
            1,
        )?;
        let budgets = vec![Quantity::from_units(100)?; 4];
        let cumulative = vec![
            Quantity::from_units(100)?,
            Quantity::from_units(200)?,
            Quantity::from_units(300)?,
            Quantity::from_units(400)?,
        ];
        let day = LiquidityDayState::new(
            1,
            1,
            instrument_id.to_owned(),
            7,
            GENERATION.to_owned(),
            1,
            HASH_C.to_owned(),
            "participant-open".to_owned(),
            HASH_F.to_owned(),
            Quantity::from_units(400)?,
            4,
            1,
            HASH_D.to_owned(),
            cumulative,
            budgets,
            HASH_E.to_owned(),
            RatePpm::from_unit_interval(1_000_000)?,
            Quantity::from_units(400)?,
            Quantity::from_units(0)?,
            vec![Quantity::from_units(0)?; 4],
            0,
            0,
            1,
        )?;
        let tick_budget = day.tick_budget()[0];
        let snapshot = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            0,
            7,
            GENERATION.to_owned(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_500)?,
            Price::from_raw(100_500)?,
            RateBps::from_minor_units(1_000_000)?,
            RateBps::from_minor_units(1_000_000)?,
            Quantity::from_units(1)?,
            Quantity::from_units(400)?,
            tick_budget,
            Quantity::from_units(400)?,
            Quantity::from_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            1,
            impact.impact_state_hash().to_owned(),
            1,
            HASH_C.to_owned(),
            HASH_B.to_owned(),
            "participant-open".to_owned(),
            HASH_F.to_owned(),
            "participant-liquidity".to_owned(),
            HASH_A.to_owned(),
            1,
        )?;
        Ok(FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            day,
            impact,
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            Price::from_raw(100_000)?,
        )?)
    }

    fn impact_policy() -> Result<FillImpactTransitionPolicyV1, Box<dyn std::error::Error>> {
        Ok(FillImpactTransitionPolicyV1::create(
            RatePpm::from_unit_interval(1_000_000)?,
            RateBps::from_minor_units(20)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            "market-math-v1".to_owned(),
        )?)
    }

    fn reservation_policy() -> Result<OrderReservationPolicyV1, Box<dyn std::error::Error>> {
        Ok(OrderReservationPolicyV1::new(
            "runtime-reservation-v1".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            Money::zero(),
        )?)
    }

    fn markets(
        ids: &[&str],
    ) -> Result<BTreeMap<String, RuntimeCompositionMarketV1>, Box<dyn std::error::Error>> {
        let mut values = BTreeMap::new();
        for id in ids {
            values.insert(
                (*id).to_owned(),
                RuntimeCompositionMarketV1::new(state(id)?, None)?,
            );
        }
        Ok(values)
    }

    #[test]
    fn single_lane_identity_matches_frozen_vector() -> Result<(), Box<dyn std::error::Error>> {
        let markets = markets(&["equity:a"])?;
        let identity = derive_runtime_identity_v1(
            "runtime-vector-single",
            GENERATION,
            &markets,
            &impact_policy()?,
            &reservation_policy()?,
            &MarketRuntimeConfigurationV1::new("equity:a".to_owned(), true, 256, true, false)?,
        )?;
        assert_eq!(
            "eef7ce9e05243b996ef4553099644f5b2594b9ae3e2ff4fdfe7d2ad07352ed2f",
            impact_policy()?.policy_hash()
        );
        assert_eq!(
            "a844f9373e28e1f1cc7593eded6601bef690a124ea4c6857672aadf1178797cb",
            reservation_policy()?.policy_hash()
        );
        assert_eq!(
            "8c0e94aa81d45f7f1ac3c51cd74a94e8427abddd5aa9508393f6577948011404",
            markets["equity:a"].state().snapshot().snapshot_hash()
        );
        assert_eq!(
            "11b54d7e07550acd6daffce82f1c0bff2cb75f4880560b6aeadeb96954865681",
            identity.composition_hash
        );
        assert_eq!(RUNTIME_COMPONENT_NAMES_V1.len(), identity.components.len());
        assert_eq!("LEDGER", identity.components[0].component_name);
        assert_eq!(
            "runtime-vector-single/LEDGER",
            identity.components[0].component_id
        );
        assert_eq!(
            "runtime-vector-single/TERMINATION_EVIDENCE",
            identity.components[11].component_id
        );
        Ok(())
    }

    #[test]
    fn multi_lane_identity_and_recovered_portfolio_match_frozen_vector(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let markets = markets(&["equity:b", "equity:a"])?;
        let impact = impact_policy()?;
        let reservation = reservation_policy()?;
        let configuration =
            MarketRuntimeConfigurationV1::new("equity:a".to_owned(), true, 2, true, false)?;
        assert_eq!(
            "272325d93775c42299cef4e232e7ccc4159725ee61fd2ac6d7dd7f14e93b45b1",
            configuration.configuration_hash()
        );
        let identity = derive_runtime_identity_v1(
            "runtime-vector-multi",
            GENERATION,
            &markets,
            &impact,
            &reservation,
            &configuration,
        )?;
        assert_eq!(
            "a0e6e1fea662a46d06a35680f8cd517c1d285d8f5ed16bdce22edcfeae38fb39",
            identity.composition_hash
        );
        let component_ids = identity
            .components
            .iter()
            .map(|component| component.component_id.clone())
            .collect::<Vec<_>>();
        assert_eq!(
            identity.composition_hash,
            recovered_portfolio_composition_hash_v1(
                "runtime-vector-multi",
                GENERATION,
                "equity:a",
                &markets,
                &impact,
                &reservation,
                &component_ids,
            )?
        );
        Ok(())
    }

    #[test]
    fn zero_instrument_limit_accepts_more_than_legacy_256_markets(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let instrument_ids = (0..257)
            .map(|index| format!("equity:{index:03}"))
            .collect::<Vec<_>>();
        let instrument_refs = instrument_ids
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>();
        let markets = markets(&instrument_refs)?;
        let impact = impact_policy()?;
        let reservation = reservation_policy()?;

        for maximum in [0_u32, 257] {
            let configuration = MarketRuntimeConfigurationV1::new(
                "equity:000".to_owned(),
                true,
                maximum,
                true,
                false,
            )?;
            derive_runtime_identity_v1(
                "runtime-many-markets",
                GENERATION,
                &markets,
                &impact,
                &reservation,
                &configuration,
            )?;
        }

        let limited =
            MarketRuntimeConfigurationV1::new("equity:000".to_owned(), true, 256, true, false)?;
        assert_eq!(
            Err(RuntimeCompositionErrorV1::InvalidInput),
            derive_runtime_identity_v1(
                "runtime-many-markets",
                GENERATION,
                &markets,
                &impact,
                &reservation,
                &limited,
            )
        );
        Ok(())
    }

    #[test]
    fn rejects_missing_primary_empty_components_and_tampered_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let markets = markets(&["equity:a"])?;
        let impact = impact_policy()?;
        let reservation = reservation_policy()?;
        let missing_primary =
            MarketRuntimeConfigurationV1::new("equity:missing".to_owned(), true, 1, true, false)?;
        assert_eq!(
            Err(RuntimeCompositionErrorV1::InvalidInput),
            derive_runtime_identity_v1(
                "runtime-vector-single",
                GENERATION,
                &markets,
                &impact,
                &reservation,
                &missing_primary,
            )
        );
        assert_eq!(
            Err(RuntimeCompositionErrorV1::InvalidInput),
            recovered_portfolio_composition_hash_v1(
                "runtime-vector-single",
                GENERATION,
                "equity:a",
                &markets,
                &impact,
                &reservation,
                &[],
            )
        );
        assert_eq!(
            Err(RuntimeCompositionErrorV1::InvalidInput),
            recovered_portfolio_composition_hash_v1(
                "runtime-vector-single",
                GENERATION,
                "equity:missing",
                &markets,
                &impact,
                &reservation,
                &["runtime-vector-single/LEDGER".to_owned()],
            )
        );
        let tampered_configuration = MarketRuntimeConfigurationV1::with_declared_hash(
            "equity:a".to_owned(),
            true,
            1,
            true,
            false,
            "0".repeat(64),
        );
        assert_eq!(
            Err(RuntimeCompositionErrorV1::HashMismatch),
            tampered_configuration
        );
        Ok(())
    }
}
