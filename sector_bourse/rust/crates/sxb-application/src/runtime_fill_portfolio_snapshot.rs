//! 多标的成交快照组合值及其规范状态哈希。
//! 边界：只接受同一 generation、非空 lane 集合和共享冲击策略，不执行 I/O 或发布。
//! 风险：lane 排序、主标的唯一性和组合哈希必须与计划 codec 保持一致。

use crate::{ApplicationError, ApplicationErrorCode, RuntimeFillSnapshotV1};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_market::FillImpactTransitionPolicyV1;

const HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_PORTFOLIO_SNAPSHOT_V1";

/// 不可变确定性组合的成交 snapshots 用于 multiple instruments。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeFillPortfolioSnapshotV1 {
    primary_instrument_id: String,
    markets: BTreeMap<String, RuntimeFillSnapshotV1>,
    instrument_ids: Vec<String>,
    impact_transition_policy: FillImpactTransitionPolicyV1,
    state_hash: String,
}

impl RuntimeFillPortfolioSnapshotV1 {
    /// 创建并校验一个完整的多标的成交组合。
    pub fn new(
        primary_instrument_id: String,
        markets: BTreeMap<String, RuntimeFillSnapshotV1>,
    ) -> Result<Self, ApplicationError> {
        let primary_instrument_id =
            require_identifier(primary_instrument_id, "primaryInstrumentId", 128)?;
        if markets.is_empty() {
            return Err(failure("fillsByInstrument must not be empty"));
        }
        let mut policy: Option<FillImpactTransitionPolicyV1> = None;
        let mut generation: Option<String> = None;
        let mut initial_day = None;
        let mut initial_tick = None;
        let mut current_day = None;
        let mut current_tick = None;
        for (instrument_id, fills) in &markets {
            require_identifier(instrument_id.clone(), "instrumentId", 128)?;
            let initial = fills
                .market_history()
                .first()
                .ok_or_else(|| failure("fill snapshot history is empty"))?;
            let current = fills
                .market_history()
                .last()
                .ok_or_else(|| failure("fill snapshot history is empty"))?;
            require(
                initial.snapshot().instrument_id() == instrument_id
                    && current.snapshot().instrument_id() == instrument_id,
                "fill lane key differs from initial/current instrument",
            )?;
            if let Some(expected) = &policy {
                require(
                    expected == fills.impact_transition_policy()
                        && generation.as_deref() == Some(initial.snapshot().generation_id())
                        && initial_day == Some(initial.snapshot().day_id())
                        && initial_tick == Some(initial.snapshot().tick())
                        && current_day == Some(current.snapshot().day_id())
                        && current_tick == Some(current.snapshot().tick()),
                    &format!(
                        "fill lane clock, generation, or policy differs from portfolio baseline: {instrument_id}"
                    ),
                )?;
            } else {
                policy = Some(fills.impact_transition_policy().clone());
                generation = Some(initial.snapshot().generation_id().to_owned());
                initial_day = Some(initial.snapshot().day_id());
                initial_tick = Some(initial.snapshot().tick());
                current_day = Some(current.snapshot().day_id());
                current_tick = Some(current.snapshot().tick());
            }
        }
        require(
            markets.contains_key(&primary_instrument_id),
            "primaryInstrumentId is not present in fillsByInstrument",
        )?;
        let instrument_ids = markets.keys().cloned().collect();
        let policy = policy.ok_or_else(|| failure("fillsByInstrument must not be empty"))?;
        let mut portfolio = Self {
            primary_instrument_id,
            markets,
            instrument_ids,
            impact_transition_policy: policy,
            state_hash: String::new(),
        };
        portfolio.state_hash = portfolio.compute_hash()?;
        Ok(portfolio)
    }

    /// 返回 primary 标的使用由旧版读取。
    #[must_use]
    pub fn primary_instrument_id(&self) -> &str {
        &self.primary_instrument_id
    }

    /// 返回 primary 成交快照。
    #[must_use]
    pub fn primary(&self) -> &RuntimeFillSnapshotV1 {
        // constructor 验证该 primary 键存在。
        &self.markets[&self.primary_instrument_id]
    }

    /// 返回全部 lane 身份在 lexical 订单。
    #[must_use]
    pub fn instrument_ids(&self) -> &[String] {
        &self.instrument_ids
    }

    /// 返回全部 lane snapshots 在 lexical 标的订单。
    #[must_use]
    pub const fn markets(&self) -> &BTreeMap<String, RuntimeFillSnapshotV1> {
        &self.markets
    }

    /// 返回共享冲击-迁移策略。
    #[must_use]
    pub const fn impact_transition_policy(&self) -> &FillImpactTransitionPolicyV1 {
        &self.impact_transition_policy
    }

    /// 返回规范组合状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回 common 代 id 的每个 lane。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        self.primary()
            .market_history()
            .first()
            .map_or("", |state| state.snapshot().generation_id())
    }

    /// 返回规范 StateStore MARKET part 键用于 diagnostics。
    #[must_use]
    pub fn part_key(&self) -> String {
        format!("sector_bourse.gen.{}.market", self.generation_id())
    }

    fn compute_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = CanonicalWriter::new(HASH_DOMAIN).map_err(map_canonical)?;
        text(&mut writer, &self.primary_instrument_id)?;
        text(&mut writer, self.impact_transition_policy.policy_hash())?;
        text(&mut writer, &self.markets.len().to_string())?;
        for (instrument_id, fills) in &self.markets {
            text(&mut writer, instrument_id)?;
            text(&mut writer, fills.state_hash())?;
        }
        Ok(writer.finish_hex())
    }
}

fn require_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, ApplicationError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be visible ASCII without spaces"
        )));
    }
    Ok(value)
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ApplicationError> {
    writer.text(value).map_err(map_canonical)
}

fn map_canonical(error: sxb_canonical::CanonicalError) -> ApplicationError {
    failure(format!("canonical fill portfolio encoding failed: {error}"))
}

fn require(condition: bool, message: &str) -> Result<(), ApplicationError> {
    if condition {
        Ok(())
    } else {
        Err(failure(message))
    }
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::Fill, message)
}
