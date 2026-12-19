//! 成交 journal 和参与者归因的不可变幂等证据。
//!
//! 值绑定成交、generation、参与者输入、市场基准、账本交易、提案、可选 remainder、成交数量与
//! 价格、成交前后快照/日状态/冲击状态哈希及可选阶段 3 证据。构造与解码必须验证标识和哈希引用。
//!
//! 本模块只保存解释和栅栏值，不发布成交、不修改市场、不读取账本、不持久化，也不持有游戏对象。
//! 跨 owner 闭包和物理 MARKET part 由应用层及 StateStore 组合根负责。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use super::{require_hash_reference, require_visible_identifier, MarketError, MarketErrorCode};
use sxb_types::{GenerationId, Price, Quantity, RateBps};

/// 不可变幂等且载荷栅栏用于一个成交 journal 条目。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillJournalEntryV1 {
    journal_idempotency_key: String,
    fill_id: String,
    generation_id: GenerationId,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    ledger_transaction_id: String,
    expected_ledger_version: u64,
    participant_impact_record_id: String,
    proposal_id: String,
    remainder_instruction_id: Option<String>,
    fill_quantity: Quantity,
    fill_price: Price,
    snapshot_before_hash: String,
    snapshot_after_hash: String,
    day_state_before_hash: String,
    day_state_after_hash: String,
    impact_state_before_hash: String,
    impact_state_after_hash: String,
    impact_transition_policy_hash: String,
    stage3_evidence_hash: Option<String>,
}

impl FillJournalEntryV1 {
    /// 创建一个完整地已校验成交 journal 栅栏。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        journal_idempotency_key: String,
        fill_id: String,
        generation_id: GenerationId,
        participant_liquidity_input_hash: String,
        market_base_snapshot_hash: String,
        ledger_transaction_id: String,
        expected_ledger_version: u64,
        participant_impact_record_id: String,
        proposal_id: String,
        remainder_instruction_id: Option<String>,
        fill_quantity: Quantity,
        fill_price: Price,
        snapshot_before_hash: String,
        snapshot_after_hash: String,
        day_state_before_hash: String,
        day_state_after_hash: String,
        impact_state_before_hash: String,
        impact_state_after_hash: String,
        impact_transition_policy_hash: String,
        stage3_evidence_hash: Option<String>,
    ) -> Result<Self, MarketError> {
        if fill_quantity.units() <= 0 {
            return Err(error("fillQuantity must be positive"));
        }
        Ok(Self {
            journal_idempotency_key: require_visible_identifier(
                journal_idempotency_key,
                "journalIdempotencyKey",
                256,
            )?,
            fill_id: require_visible_identifier(fill_id, "fillId", 128)?,
            generation_id,
            participant_liquidity_input_hash: require_hash_reference(
                participant_liquidity_input_hash,
                "participantLiquidityInputHash",
            )?,
            market_base_snapshot_hash: require_hash_reference(
                market_base_snapshot_hash,
                "marketBaseSnapshotHash",
            )?,
            ledger_transaction_id: require_visible_identifier(
                ledger_transaction_id,
                "ledgerTransactionId",
                128,
            )?,
            expected_ledger_version,
            participant_impact_record_id: require_visible_identifier(
                participant_impact_record_id,
                "participantImpactRecordId",
                128,
            )?,
            proposal_id: require_visible_identifier(proposal_id, "proposalId", 128)?,
            remainder_instruction_id: remainder_instruction_id
                .map(|value| require_visible_identifier(value, "remainderInstructionId", 128))
                .transpose()?,
            fill_quantity,
            fill_price,
            snapshot_before_hash: require_hash_reference(
                snapshot_before_hash,
                "snapshotBeforeHash",
            )?,
            snapshot_after_hash: require_hash_reference(snapshot_after_hash, "snapshotAfterHash")?,
            day_state_before_hash: require_hash_reference(
                day_state_before_hash,
                "dayStateBeforeHash",
            )?,
            day_state_after_hash: require_hash_reference(
                day_state_after_hash,
                "dayStateAfterHash",
            )?,
            impact_state_before_hash: require_hash_reference(
                impact_state_before_hash,
                "impactStateBeforeHash",
            )?,
            impact_state_after_hash: require_hash_reference(
                impact_state_after_hash,
                "impactStateAfterHash",
            )?,
            impact_transition_policy_hash: require_hash_reference(
                impact_transition_policy_hash,
                "impactTransitionPolicyHash",
            )?,
            stage3_evidence_hash: stage3_evidence_hash
                .map(|value| require_hash_reference(value, "stage3EvidenceHash"))
                .transpose()?,
        })
    }

    /// 返回稳定 journal 键。
    #[must_use]
    pub fn journal_idempotency_key(&self) -> &str {
        &self.journal_idempotency_key
    }
    /// 返回成交身份。
    #[must_use]
    pub fn fill_id(&self) -> &str {
        &self.fill_id
    }
    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }
    /// 返回参与者输入哈希。
    #[must_use]
    pub fn participant_liquidity_input_hash(&self) -> &str {
        &self.participant_liquidity_input_hash
    }
    /// 返回市场基准哈希。
    #[must_use]
    pub fn market_base_snapshot_hash(&self) -> &str {
        &self.market_base_snapshot_hash
    }
    /// 返回账本交易身份。
    #[must_use]
    pub fn ledger_transaction_id(&self) -> &str {
        &self.ledger_transaction_id
    }
    /// 返回预期账本版本。
    #[must_use]
    pub const fn expected_ledger_version(&self) -> u64 {
        self.expected_ledger_version
    }
    /// 返回 attribution 记录身份。
    #[must_use]
    pub fn participant_impact_record_id(&self) -> &str {
        &self.participant_impact_record_id
    }
    /// 返回提案身份。
    #[must_use]
    pub fn proposal_id(&self) -> &str {
        &self.proposal_id
    }
    /// 返回可选 remainder 身份。
    #[must_use]
    pub fn remainder_instruction_id(&self) -> Option<&str> {
        self.remainder_instruction_id.as_deref()
    }
    /// 返回成交数量。
    #[must_use]
    pub const fn fill_quantity(&self) -> Quantity {
        self.fill_quantity
    }
    /// 返回成交价格。
    #[must_use]
    pub const fn fill_price(&self) -> Price {
        self.fill_price
    }
    /// 返回先前快照哈希。
    #[must_use]
    pub fn snapshot_before_hash(&self) -> &str {
        &self.snapshot_before_hash
    }
    /// 返回下一个快照哈希。
    #[must_use]
    pub fn snapshot_after_hash(&self) -> &str {
        &self.snapshot_after_hash
    }
    /// 返回先前日-状态哈希。
    #[must_use]
    pub fn day_state_before_hash(&self) -> &str {
        &self.day_state_before_hash
    }
    /// 返回下一个日-状态哈希。
    #[must_use]
    pub fn day_state_after_hash(&self) -> &str {
        &self.day_state_after_hash
    }
    /// 返回先前冲击-状态哈希。
    #[must_use]
    pub fn impact_state_before_hash(&self) -> &str {
        &self.impact_state_before_hash
    }
    /// 返回下一个冲击-状态哈希。
    #[must_use]
    pub fn impact_state_after_hash(&self) -> &str {
        &self.impact_state_after_hash
    }
    /// 返回冲击策略哈希。
    #[must_use]
    pub fn impact_transition_policy_hash(&self) -> &str {
        &self.impact_transition_policy_hash
    }
    /// 返回可选阶段 3 证据哈希。
    #[must_use]
    pub fn stage3_evidence_hash(&self) -> Option<&str> {
        self.stage3_evidence_hash.as_deref()
    }
}

/// 解释一笔已提交成交的不可变归因记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillParticipantImpactRecordV1 {
    participant_impact_record_id: String,
    fill_id: String,
    generation_id: GenerationId,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    fill_quantity: Quantity,
    fill_price: Price,
    tick_consumed_before: Quantity,
    tick_consumed_after: Quantity,
    day_consumed_before: Quantity,
    day_consumed_after: Quantity,
    permanent_impact_before: RateBps,
    permanent_impact_after: RateBps,
    inventory_pressure_before: RateBps,
    inventory_pressure_after: RateBps,
    snapshot_before_hash: String,
    snapshot_after_hash: String,
    day_state_before_hash: String,
    day_state_after_hash: String,
    impact_state_before_hash: String,
    impact_state_after_hash: String,
    ledger_transaction_id: String,
}

impl FillParticipantImpactRecordV1 {
    /// 创建一个栅栏完整的归因记录。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        participant_impact_record_id: String,
        fill_id: String,
        generation_id: GenerationId,
        instrument_id: String,
        tick: u64,
        day_id: u64,
        participant_liquidity_input_hash: String,
        market_base_snapshot_hash: String,
        fill_quantity: Quantity,
        fill_price: Price,
        tick_consumed_before: Quantity,
        tick_consumed_after: Quantity,
        day_consumed_before: Quantity,
        day_consumed_after: Quantity,
        permanent_impact_before: RateBps,
        permanent_impact_after: RateBps,
        inventory_pressure_before: RateBps,
        inventory_pressure_after: RateBps,
        snapshot_before_hash: String,
        snapshot_after_hash: String,
        day_state_before_hash: String,
        day_state_after_hash: String,
        impact_state_before_hash: String,
        impact_state_after_hash: String,
        ledger_transaction_id: String,
    ) -> Result<Self, MarketError> {
        if fill_quantity.units() <= 0 {
            return Err(error("fillQuantity must be positive"));
        }
        Ok(Self {
            participant_impact_record_id: require_visible_identifier(
                participant_impact_record_id,
                "participantImpactRecordId",
                128,
            )?,
            fill_id: require_visible_identifier(fill_id, "fillId", 128)?,
            generation_id,
            instrument_id: require_visible_identifier(instrument_id, "instrumentId", 128)?,
            tick,
            day_id,
            participant_liquidity_input_hash: require_hash_reference(
                participant_liquidity_input_hash,
                "participantLiquidityInputHash",
            )?,
            market_base_snapshot_hash: require_hash_reference(
                market_base_snapshot_hash,
                "marketBaseSnapshotHash",
            )?,
            fill_quantity,
            fill_price,
            tick_consumed_before,
            tick_consumed_after,
            day_consumed_before,
            day_consumed_after,
            permanent_impact_before,
            permanent_impact_after,
            inventory_pressure_before,
            inventory_pressure_after,
            snapshot_before_hash: require_hash_reference(
                snapshot_before_hash,
                "snapshotBeforeHash",
            )?,
            snapshot_after_hash: require_hash_reference(snapshot_after_hash, "snapshotAfterHash")?,
            day_state_before_hash: require_hash_reference(
                day_state_before_hash,
                "dayStateBeforeHash",
            )?,
            day_state_after_hash: require_hash_reference(
                day_state_after_hash,
                "dayStateAfterHash",
            )?,
            impact_state_before_hash: require_hash_reference(
                impact_state_before_hash,
                "impactStateBeforeHash",
            )?,
            impact_state_after_hash: require_hash_reference(
                impact_state_after_hash,
                "impactStateAfterHash",
            )?,
            ledger_transaction_id: require_visible_identifier(
                ledger_transaction_id,
                "ledgerTransactionId",
                128,
            )?,
        })
    }

    /// 返回稳定记录身份。
    #[must_use]
    pub fn participant_impact_record_id(&self) -> &str {
        &self.participant_impact_record_id
    }
    /// 返回成交身份。
    #[must_use]
    pub fn fill_id(&self) -> &str {
        &self.fill_id
    }
    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }
    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }
    /// 返回执行 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }
    /// 返回日 身份。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }
    /// 返回参与者输入哈希。
    #[must_use]
    pub fn participant_liquidity_input_hash(&self) -> &str {
        &self.participant_liquidity_input_hash
    }
    /// 返回市场基准哈希。
    #[must_use]
    pub fn market_base_snapshot_hash(&self) -> &str {
        &self.market_base_snapshot_hash
    }
    /// 返回成交数量。
    #[must_use]
    pub const fn fill_quantity(&self) -> Quantity {
        self.fill_quantity
    }
    /// 返回成交价格。
    #[must_use]
    pub const fn fill_price(&self) -> Price {
        self.fill_price
    }
    /// 返回 tick 消耗之前成交。
    #[must_use]
    pub const fn tick_consumed_before(&self) -> Quantity {
        self.tick_consumed_before
    }
    /// 返回 tick 消耗之后成交。
    #[must_use]
    pub const fn tick_consumed_after(&self) -> Quantity {
        self.tick_consumed_after
    }
    /// 返回日 消耗之前成交。
    #[must_use]
    pub const fn day_consumed_before(&self) -> Quantity {
        self.day_consumed_before
    }
    /// 返回日 消耗之后成交。
    #[must_use]
    pub const fn day_consumed_after(&self) -> Quantity {
        self.day_consumed_after
    }
    /// 返回永久冲击之前成交。
    #[must_use]
    pub const fn permanent_impact_before(&self) -> RateBps {
        self.permanent_impact_before
    }
    /// 返回永久冲击之后成交。
    #[must_use]
    pub const fn permanent_impact_after(&self) -> RateBps {
        self.permanent_impact_after
    }
    /// 返回库存压力之前成交。
    #[must_use]
    pub const fn inventory_pressure_before(&self) -> RateBps {
        self.inventory_pressure_before
    }
    /// 返回库存压力之后成交。
    #[must_use]
    pub const fn inventory_pressure_after(&self) -> RateBps {
        self.inventory_pressure_after
    }
    /// 返回先前快照哈希。
    #[must_use]
    pub fn snapshot_before_hash(&self) -> &str {
        &self.snapshot_before_hash
    }
    /// 返回下一个快照哈希。
    #[must_use]
    pub fn snapshot_after_hash(&self) -> &str {
        &self.snapshot_after_hash
    }
    /// 返回先前日-状态哈希。
    #[must_use]
    pub fn day_state_before_hash(&self) -> &str {
        &self.day_state_before_hash
    }
    /// 返回下一个日-状态哈希。
    #[must_use]
    pub fn day_state_after_hash(&self) -> &str {
        &self.day_state_after_hash
    }
    /// 返回先前冲击-状态哈希。
    #[must_use]
    pub fn impact_state_before_hash(&self) -> &str {
        &self.impact_state_before_hash
    }
    /// 返回下一个冲击-状态哈希。
    #[must_use]
    pub fn impact_state_after_hash(&self) -> &str {
        &self.impact_state_after_hash
    }
    /// 返回账本交易身份。
    #[must_use]
    pub fn ledger_transaction_id(&self) -> &str {
        &self.ledger_transaction_id
    }
}

fn error(diagnostic: impl Into<String>) -> MarketError {
    MarketError::new(MarketErrorCode::InvalidState, diagnostic)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hash(value: char) -> String {
        value.to_string().repeat(64)
    }

    fn generation() -> Result<GenerationId, sxb_types::DomainError> {
        GenerationId::from_numeric(1)
    }

    #[test]
    fn evidence_values_accept_fenced_java_shapes() -> Result<(), Box<dyn std::error::Error>> {
        let journal = FillJournalEntryV1::new(
            "journal.fill.0001".to_owned(),
            "fill.0001".to_owned(),
            generation()?,
            hash('a'),
            hash('b'),
            "tx.0001".to_owned(),
            2,
            "impact.0001".to_owned(),
            "proposal.0001".to_owned(),
            Some("remainder.0001".to_owned()),
            Quantity::from_units(5)?,
            Price::from_raw(100_000)?,
            hash('c'),
            hash('d'),
            hash('e'),
            hash('f'),
            hash('1'),
            hash('2'),
            hash('3'),
            Some(hash('4')),
        )?;
        assert_eq!(journal.fill_quantity().units(), 5);
        assert_eq!(journal.stage3_evidence_hash(), Some(hash('4').as_str()));

        let impact = FillParticipantImpactRecordV1::new(
            "impact.0001".to_owned(),
            "fill.0001".to_owned(),
            generation()?,
            "equity.aaa".to_owned(),
            2,
            1,
            hash('a'),
            hash('b'),
            Quantity::from_units(5)?,
            Price::from_raw(100_000)?,
            Quantity::from_units(1)?,
            Quantity::from_units(6)?,
            Quantity::from_units(10)?,
            Quantity::from_units(15)?,
            RateBps::from_minor_units(1)?,
            RateBps::from_minor_units(2)?,
            RateBps::from_minor_units(-1)?,
            RateBps::from_minor_units(1)?,
            hash('c'),
            hash('d'),
            hash('e'),
            hash('f'),
            hash('1'),
            hash('2'),
            "tx.0001".to_owned(),
        )?;
        assert_eq!(impact.tick(), 2);
        assert_eq!(impact.day_id(), 1);
        Ok(())
    }

    #[test]
    fn evidence_values_reject_zero_quantity_and_bad_hash() -> Result<(), Box<dyn std::error::Error>>
    {
        let zero = FillJournalEntryV1::new(
            "journal.fill.0001".to_owned(),
            "fill.0001".to_owned(),
            generation()?,
            hash('a'),
            hash('b'),
            "tx.0001".to_owned(),
            0,
            "impact.0001".to_owned(),
            "proposal.0001".to_owned(),
            None,
            Quantity::from_units(0)?,
            Price::from_raw(100_000)?,
            hash('c'),
            hash('d'),
            hash('e'),
            hash('f'),
            hash('1'),
            hash('2'),
            hash('3'),
            None,
        );
        assert_eq!(
            zero.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidState)
        );

        let bad_hash = FillJournalEntryV1::new(
            "journal.fill.0001".to_owned(),
            "fill.0001".to_owned(),
            generation()?,
            "not-a-hash".to_owned(),
            hash('b'),
            "tx.0001".to_owned(),
            0,
            "impact.0001".to_owned(),
            "proposal.0001".to_owned(),
            None,
            Quantity::from_units(1)?,
            Price::from_raw(100_000)?,
            hash('c'),
            hash('d'),
            hash('e'),
            hash('f'),
            hash('1'),
            hash('2'),
            hash('3'),
            None,
        );
        assert_eq!(
            bad_hash.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidHash)
        );
        Ok(())
    }
}
