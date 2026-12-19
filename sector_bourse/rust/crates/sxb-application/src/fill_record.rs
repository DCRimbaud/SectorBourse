//! 已提交现金成交的完整不可变 value envelope。
//!
//! envelope 绑定成交前后市场状态、执行意图、成交提案、可选 remainder、账本交易、费用、
//! attribution、journal、冲击策略和可选阶段 3 批次证据；构造时校验身份、generation、账户、
//! 标的和所有跨记录哈希。
//!
//! 构造 envelope 本身不自动执行完整经济闭包，也不授予发布能力；调用方必须显式运行闭包校验。
//! 本模块不访问文件、存档、JNI、游戏、UI 或可变 owner。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use crate::contract_text::require_identifier;
use crate::{ApplicationError, ApplicationErrorCode, FillStagedCommitStage3EvidenceV1};
use sxb_ledger::{LedgerStatus, LedgerTransaction, LedgerTransactionKind};
use sxb_market::{
    FillImpactTransitionPolicyV1, FillJournalEntryV1, FillParticipantImpactRecordV1,
    FillStagedCommitMarketStateV1,
};
use sxb_orders::{ExecutionIntentV1, FillProposalV1, OrderSide, RemainderInstructionV1};
use sxb_types::{GenerationId, Money};

/// 完整不可变 envelope 用于一个已提交 cash-fill 记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillStagedCommitRecordV1 {
    fill_id: String,
    account_id: String,
    generation_id: GenerationId,
    before_market_state: FillStagedCommitMarketStateV1,
    after_market_state: FillStagedCommitMarketStateV1,
    intent: ExecutionIntentV1,
    proposal: FillProposalV1,
    remainder_instruction: Option<RemainderInstructionV1>,
    ledger_transaction: LedgerTransaction,
    fee: Money,
    ledger_staging_token_id: String,
    attribution_record: FillParticipantImpactRecordV1,
    journal_entry: FillJournalEntryV1,
    impact_transition_policy: FillImpactTransitionPolicyV1,
    stage3_evidence: Option<FillStagedCommitStage3EvidenceV1>,
}

impl FillStagedCommitRecordV1 {
    /// 创建且校验完整记录身份/哈希 envelope。
    #[allow(clippy::too_many_arguments)]
    pub fn new_envelope(
        fill_id: String,
        account_id: String,
        generation_id: GenerationId,
        before_market_state: FillStagedCommitMarketStateV1,
        after_market_state: FillStagedCommitMarketStateV1,
        intent: ExecutionIntentV1,
        proposal: FillProposalV1,
        remainder_instruction: Option<RemainderInstructionV1>,
        ledger_transaction: LedgerTransaction,
        fee: Money,
        ledger_staging_token_id: String,
        attribution_record: FillParticipantImpactRecordV1,
        journal_entry: FillJournalEntryV1,
        impact_transition_policy: FillImpactTransitionPolicyV1,
        stage3_evidence: Option<FillStagedCommitStage3EvidenceV1>,
    ) -> Result<Self, ApplicationError> {
        let fill_id = require_identifier(fill_id, "fillId", 128)?;
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let ledger_staging_token_id =
            require_identifier(ledger_staging_token_id, "ledgerStagingTokenId", 128)?;
        if fee.minor_units() < 0 {
            return Err(failure("fee must be non-negative"));
        }
        let record = Self {
            fill_id,
            account_id,
            generation_id,
            before_market_state,
            after_market_state,
            intent,
            proposal,
            remainder_instruction,
            ledger_transaction,
            fee,
            ledger_staging_token_id,
            attribution_record,
            journal_entry,
            impact_transition_policy,
            stage3_evidence,
        };
        record.validate_envelope()?;
        Ok(record)
    }

    /// 返回成交身份。
    #[must_use]
    pub fn fill_id(&self) -> &str {
        &self.fill_id
    }

    /// 返回所属账本账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回保存代栅栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回成交前的已提交市场状态。
    #[must_use]
    pub const fn before_market_state(&self) -> &FillStagedCommitMarketStateV1 {
        &self.before_market_state
    }

    /// 返回已提交 post-fill 市场状态。
    #[must_use]
    pub const fn after_market_state(&self) -> &FillStagedCommitMarketStateV1 {
        &self.after_market_state
    }

    /// 返回执行意图。
    #[must_use]
    pub const fn intent(&self) -> &ExecutionIntentV1 {
        &self.intent
    }

    /// 返回成交提案。
    #[must_use]
    pub const fn proposal(&self) -> &FillProposalV1 {
        &self.proposal
    }

    /// 返回可选 remainder 指令。
    #[must_use]
    pub const fn remainder_instruction(&self) -> Option<&RemainderInstructionV1> {
        self.remainder_instruction.as_ref()
    }

    /// 返回已提交账本交易。
    #[must_use]
    pub const fn ledger_transaction(&self) -> &LedgerTransaction {
        &self.ledger_transaction
    }

    /// 返回非负结算费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }

    /// 返回 opaque 账本 staging-token 身份。
    #[must_use]
    pub fn ledger_staging_token_id(&self) -> &str {
        &self.ledger_staging_token_id
    }

    /// 返回参与者 attribution 记录。
    #[must_use]
    pub const fn attribution_record(&self) -> &FillParticipantImpactRecordV1 {
        &self.attribution_record
    }

    /// 返回 journal 幂等且载荷栅栏。
    #[must_use]
    pub const fn journal_entry(&self) -> &FillJournalEntryV1 {
        &self.journal_entry
    }

    /// 返回精确冲击迁移策略。
    #[must_use]
    pub const fn impact_transition_policy(&self) -> &FillImpactTransitionPolicyV1 {
        &self.impact_transition_policy
    }

    /// 返回 audited 冲击-策略哈希。
    #[must_use]
    pub fn impact_transition_policy_hash(&self) -> &str {
        self.impact_transition_policy.policy_hash()
    }

    /// 返回可选阶段 3 已提交-批次证据。
    #[must_use]
    pub const fn stage3_evidence(&self) -> Option<&FillStagedCommitStage3EvidenceV1> {
        self.stage3_evidence.as_ref()
    }

    /// 校验精确账本名义金额, 费用, 来源身份, 且结算 postings。
    pub fn validate_ledger_economics(&self) -> Result<(), ApplicationError> {
        crate::fill_ledger_economics::validate(self)
    }

    /// 校验预算, 市场-迁移, 阶段 3 批次, 且账本 economic 闭包。
    pub fn validate_closure(&self) -> Result<(), ApplicationError> {
        crate::fill_closure::validate(self)
    }

    fn validate_envelope(&self) -> Result<(), ApplicationError> {
        let generation = self.generation_id.to_string();
        let before_snapshot = self.before_market_state.snapshot();
        let before_day = self.before_market_state.day_state();
        let before_impact = self.before_market_state.impact_state();
        let after_snapshot = self.after_market_state.snapshot();
        let after_day = self.after_market_state.day_state();
        let after_impact = self.after_market_state.impact_state();

        require(
            self.intent.generation_id() == self.generation_id
                && self.proposal.generation_id() == self.generation_id
                && self.attribution_record.generation_id() == self.generation_id
                && self.journal_entry.generation_id() == self.generation_id,
            "record generation does not match child records",
        )?;
        for (snapshot, day, impact) in [
            (before_snapshot, before_day, before_impact),
            (after_snapshot, after_day, after_impact),
        ] {
            require(
                snapshot.generation_id() == generation
                    && day.generation_id() == generation
                    && snapshot.instrument_id() == self.intent.instrument_id()
                    && day.instrument_id() == self.intent.instrument_id()
                    && impact.instrument_id() == self.intent.instrument_id(),
                "record market-state identity is inconsistent",
            )?;
        }
        require(
            self.fill_id == self.attribution_record.fill_id()
                && self.fill_id == self.journal_entry.fill_id()
                && self.account_id == self.ledger_transaction.account_id()
                && self.attribution_record.instrument_id() == self.intent.instrument_id(),
            "record fill, account, instrument, or ledger identity is inconsistent",
        )?;
        require(
            self.proposal.intent_id() == self.intent.intent_id()
                && self.proposal.proposal_id() == self.journal_entry.proposal_id()
                && self.attribution_record.participant_impact_record_id()
                    == self.journal_entry.participant_impact_record_id()
                && self.ledger_transaction.transaction_id()
                    == self.attribution_record.ledger_transaction_id()
                && self.ledger_transaction.transaction_id()
                    == self.journal_entry.ledger_transaction_id(),
            "record proposal, attribution, or journal reference is inconsistent",
        )?;
        require(
            self.proposal.executable_quantity() == self.attribution_record.fill_quantity()
                && self.proposal.executable_quantity() == self.journal_entry.fill_quantity()
                && self.proposal.fill_price() == self.attribution_record.fill_price()
                && self.proposal.fill_price() == self.journal_entry.fill_price(),
            "record fill quantity or price is inconsistent",
        )?;
        require(
            self.attribution_record.participant_liquidity_input_hash()
                == self.journal_entry.participant_liquidity_input_hash()
                && self.attribution_record.participant_liquidity_input_hash()
                    == before_snapshot.participant_liquidity_input_hash()
                && self.intent.instrument_id() == before_snapshot.instrument_id()
                && self.proposal.participant_liquidity_input_hash()
                    == before_snapshot.participant_liquidity_input_hash()
                && self.proposal.market_base_snapshot_hash()
                    == before_snapshot.market_base_snapshot_hash()
                && self.attribution_record.market_base_snapshot_hash()
                    == before_snapshot.market_base_snapshot_hash(),
            "record attribution or journal market-base hash is inconsistent",
        )?;
        require(
            self.journal_entry.market_base_snapshot_hash()
                == before_snapshot.market_base_snapshot_hash(),
            "record market-base or participant-input hash is inconsistent",
        )?;
        require(
            self.journal_entry.snapshot_before_hash() == before_snapshot.snapshot_hash()
                && self.journal_entry.snapshot_after_hash() == after_snapshot.snapshot_hash()
                && self.journal_entry.day_state_before_hash()
                    == before_day.liquidity_day_state_hash()
                && self.journal_entry.day_state_after_hash()
                    == after_day.liquidity_day_state_hash()
                && self.journal_entry.impact_state_before_hash()
                    == before_impact.impact_state_hash()
                && self.journal_entry.impact_state_after_hash() == after_impact.impact_state_hash(),
            "record journal market hashes do not match committed states",
        )?;
        require(
            self.attribution_record.snapshot_before_hash()
                == self.journal_entry.snapshot_before_hash()
                && self.attribution_record.snapshot_after_hash()
                    == self.journal_entry.snapshot_after_hash()
                && self.attribution_record.day_state_before_hash()
                    == self.journal_entry.day_state_before_hash()
                && self.attribution_record.day_state_after_hash()
                    == self.journal_entry.day_state_after_hash()
                && self.attribution_record.impact_state_before_hash()
                    == self.journal_entry.impact_state_before_hash()
                && self.attribution_record.impact_state_after_hash()
                    == self.journal_entry.impact_state_after_hash(),
            "record attribution hashes do not match journal hashes",
        )?;
        require(
            self.attribution_record.permanent_impact_before() == before_impact.permanent_impact()
                && self.attribution_record.permanent_impact_after()
                    == after_impact.permanent_impact()
                && self.attribution_record.inventory_pressure_before()
                    == before_impact.inventory_pressure_bps()
                && self.attribution_record.inventory_pressure_after()
                    == after_impact.inventory_pressure_bps()
                && self.impact_transition_policy.math_algorithm_version()
                    == before_impact.math_algorithm_version()
                && self.impact_transition_policy.math_algorithm_version()
                    == after_impact.math_algorithm_version(),
            "record impact attribution or policy mathematics are inconsistent",
        )?;
        require(
            self.journal_entry.impact_transition_policy_hash()
                == self.impact_transition_policy.policy_hash(),
            "record policy hash is inconsistent",
        )?;
        require(
            self.attribution_record.tick() == before_snapshot.tick()
                && self.attribution_record.day_id() == before_snapshot.day_id()
                && self.proposal.tick() == before_snapshot.tick()
                && self.intent.sort_key().created_moment() <= before_snapshot.tick()
                && self.ledger_transaction.tick() == self.attribution_record.tick()
                && self.ledger_transaction.status() == LedgerStatus::Committed
                && self.ledger_transaction.kind() == LedgerTransactionKind::TradeSettlement,
            "record tick, day, or ledger lifecycle is inconsistent",
        )?;

        let remainder_id = self
            .remainder_instruction
            .as_ref()
            .map(RemainderInstructionV1::remainder_instruction_id);
        require(
            self.proposal.remainder_instruction_id() == remainder_id
                && self.journal_entry.remainder_instruction_id() == remainder_id,
            "record remainder closure is inconsistent",
        )?;
        if let Some(remainder) = &self.remainder_instruction {
            require(
                remainder.intent_id() == self.intent.intent_id(),
                "record remainder intent is inconsistent",
            )?;
        }

        let evidence_hash = self
            .stage3_evidence
            .as_ref()
            .map(FillStagedCommitStage3EvidenceV1::evidence_hash);
        require(
            self.journal_entry.stage3_evidence_hash() == evidence_hash,
            "record Stage 3 evidence hash is inconsistent",
        )?;
        if let Some(evidence) = &self.stage3_evidence {
            require(
                evidence.account_id() == self.account_id
                    && evidence.instrument_id() == self.intent.instrument_id(),
                "record Stage 3 account or instrument is inconsistent",
            )?;
            if self.intent.side() == OrderSide::Buy {
                require(
                    evidence.consumed_lots().is_empty()
                        && evidence.carrying_amount().minor_units() == 0,
                    "record buy fill must not consume committed lots",
                )?;
            } else {
                let consumed_quantity = evidence.consumed_quantity()?;
                require(
                    consumed_quantity == self.proposal.executable_quantity().units(),
                    "record sell fill consumed quantity is inconsistent",
                )?;
            }
        }
        Ok(())
    }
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

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_ledger::{AccountCode, LedgerPosting, LedgerStatus, LedgerTransactionKind};
    use sxb_market::{ImpactState, LiquidityDayState, LiquiditySnapshot};
    use sxb_orders::{OrderFillPolicy, OrderRiskPriority, OrderSortKeyV1, OrderType};
    use sxb_types::{Price, Quantity, RateBps, RatePpm};

    const IMPACT_FIXTURE: &str =
        include_str!("../../../fixtures/market/impact-state-v1.properties");
    const SNAPSHOT_FIXTURE: &str =
        include_str!("../../../fixtures/market/liquidity-snapshot-v1.properties");
    const DAY_FIXTURE: &str =
        include_str!("../../../fixtures/market/liquidity-day-state-v1.properties");

    struct Fixture {
        market: FillStagedCommitMarketStateV1,
        intent: ExecutionIntentV1,
        proposal: FillProposalV1,
        ledger: LedgerTransaction,
        attribution: FillParticipantImpactRecordV1,
        journal: FillJournalEntryV1,
        policy: FillImpactTransitionPolicyV1,
    }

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

    fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
        Ok(GenerationId::from_numeric(1)?)
    }

    fn impact() -> Result<ImpactState, Box<dyn std::error::Error>> {
        Ok(ImpactState::new(
            value(IMPACT_FIXTURE, "baseSchemaVersion")?.parse()?,
            value(IMPACT_FIXTURE, "baseCanonicalEncodingVersion")?.parse()?,
            value(IMPACT_FIXTURE, "baseInstrumentId")?.to_owned(),
            RateBps::from_minor_units(value(IMPACT_FIXTURE, "basePermanentImpact")?.parse()?)?,
            RateBps::from_minor_units(
                value(IMPACT_FIXTURE, "basePermanentImpactCapBps")?.parse()?,
            )?,
            RateBps::from_minor_units(value(IMPACT_FIXTURE, "baseInventoryPressureBps")?.parse()?)?,
            RateBps::from_minor_units(
                value(IMPACT_FIXTURE, "baseInventoryPressureCapBps")?.parse()?,
            )?,
            None,
            None,
            value(IMPACT_FIXTURE, "baseLastDecayTick")?.parse()?,
            value(IMPACT_FIXTURE, "baseLastFillSeq")?.parse()?,
            value(IMPACT_FIXTURE, "baseMathAlgorithmVersion")?.to_owned(),
            value(IMPACT_FIXTURE, "baseStateVersion")?.parse()?,
        )?)
    }

    fn snapshot() -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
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
            RateBps::from_minor_units(
                value(SNAPSHOT_FIXTURE, "InventoryPressureCapBps")?.parse()?,
            )?,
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

    fn day_state() -> Result<LiquidityDayState, Box<dyn std::error::Error>> {
        Ok(LiquidityDayState::new(
            value(DAY_FIXTURE, "SchemaVersion")?.parse()?,
            value(DAY_FIXTURE, "CanonicalEncodingVersion")?.parse()?,
            value(DAY_FIXTURE, "InstrumentId")?.to_owned(),
            2,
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

    fn fixture() -> Result<Fixture, Box<dyn std::error::Error>> {
        let market = FillStagedCommitMarketStateV1::new(snapshot()?, day_state()?, impact()?)?;
        let generation = generation()?;
        let sort_key = OrderSortKeyV1::new(
            OrderRiskPriority::Normal,
            Price::from_raw(100_000)?,
            0,
            1,
            "order.fill.0001".to_owned(),
        )?;
        let intent = ExecutionIntentV1::new(
            "intent.fill.0001".to_owned(),
            "request.fill.0001".to_owned(),
            generation,
            "equity:aaa".to_owned(),
            OrderSide::Buy,
            Quantity::from_units(10)?,
            OrderType::Market,
            OrderFillPolicy::PartialCancel,
            None,
            None,
            None,
            sort_key,
        )?;
        let participant_hash = market
            .snapshot()
            .participant_liquidity_input_hash()
            .to_owned();
        let base_hash = market.snapshot().market_base_snapshot_hash().to_owned();
        let proposal = FillProposalV1::new(
            "proposal.fill.0001".to_owned(),
            intent.intent_id().to_owned(),
            generation,
            5,
            Quantity::from_units(10)?,
            Price::from_raw(100_000)?,
            Price::from_raw(100_000)?,
            RateBps::from_minor_units(1)?,
            RateBps::from_minor_units(2)?,
            RateBps::from_minor_units(5)?,
            None,
            participant_hash.clone(),
            base_hash.clone(),
        )?;
        let attribution = FillParticipantImpactRecordV1::new(
            "impact.fill.0001".to_owned(),
            "fill.0001".to_owned(),
            generation,
            "equity:aaa".to_owned(),
            5,
            2,
            participant_hash.clone(),
            base_hash.clone(),
            Quantity::from_units(10)?,
            Price::from_raw(100_000)?,
            Quantity::from_units(5_000)?,
            Quantity::from_units(5_010)?,
            Quantity::from_units(5_000)?,
            Quantity::from_units(5_010)?,
            market.impact_state().permanent_impact(),
            market.impact_state().permanent_impact(),
            market.impact_state().inventory_pressure_bps(),
            market.impact_state().inventory_pressure_bps(),
            market.snapshot().snapshot_hash().to_owned(),
            market.snapshot().snapshot_hash().to_owned(),
            market.day_state().liquidity_day_state_hash().to_owned(),
            market.day_state().liquidity_day_state_hash().to_owned(),
            market.impact_state().impact_state_hash().to_owned(),
            market.impact_state().impact_state_hash().to_owned(),
            "tx.fill.0001".to_owned(),
        )?;
        let policy = FillImpactTransitionPolicyV1::create(
            RatePpm::from_unit_interval(1_000_000)?,
            RateBps::from_minor_units(20)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            value(IMPACT_FIXTURE, "baseMathAlgorithmVersion")?.to_owned(),
        )?;
        let journal = FillJournalEntryV1::new(
            "fill-journal/0000000001/fill.0001/tx.fill.0001/impact.fill.0001".to_owned(),
            "fill.0001".to_owned(),
            generation,
            market
                .snapshot()
                .participant_liquidity_input_hash()
                .to_owned(),
            market.snapshot().market_base_snapshot_hash().to_owned(),
            "tx.fill.0001".to_owned(),
            1,
            "impact.fill.0001".to_owned(),
            "proposal.fill.0001".to_owned(),
            None,
            Quantity::from_units(10)?,
            Price::from_raw(100_000)?,
            market.snapshot().snapshot_hash().to_owned(),
            market.snapshot().snapshot_hash().to_owned(),
            market.day_state().liquidity_day_state_hash().to_owned(),
            market.day_state().liquidity_day_state_hash().to_owned(),
            market.impact_state().impact_state_hash().to_owned(),
            market.impact_state().impact_state_hash().to_owned(),
            policy.policy_hash().to_owned(),
            None,
        )?;
        let ledger = LedgerTransaction::new(
            "tx.fill.0001".to_owned(),
            "acct-cash-1".to_owned(),
            "idem/fill.0001".to_owned(),
            5,
            LedgerTransactionKind::TradeSettlement,
            LedgerStatus::Committed,
            Some("fill.0001".to_owned()),
            Some("sector_bourse.fill/fill.0001".to_owned()),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::LongPosition,
                    Money::from_minor_units(1_000_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::CashFree,
                    Money::from_minor_units(1_000_000),
                )?,
            ],
        )?;
        Ok(Fixture {
            market,
            intent,
            proposal,
            ledger,
            attribution,
            journal,
            policy,
        })
    }

    #[test]
    fn record_envelope_accepts_consistent_component_fixture(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let fixture = fixture()?;
        let record = FillStagedCommitRecordV1::new_envelope(
            "fill.0001".to_owned(),
            "acct-cash-1".to_owned(),
            generation()?,
            fixture.market.clone(),
            fixture.market,
            fixture.intent,
            fixture.proposal,
            None,
            fixture.ledger,
            Money::from_minor_units(0),
            "ledger-token.fill.0001".to_owned(),
            fixture.attribution,
            fixture.journal,
            fixture.policy,
            None,
        )?;
        assert_eq!(record.fill_id(), "fill.0001");
        assert_eq!(
            record.impact_transition_policy_hash(),
            record.impact_transition_policy().policy_hash()
        );
        Ok(())
    }

    #[test]
    fn record_envelope_rejects_stage3_and_journal_binding_mismatch(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let fixture = fixture()?;
        let evidence = FillStagedCommitStage3EvidenceV1::new(
            "acct-cash-1".to_owned(),
            1,
            "a".repeat(64),
            Vec::new(),
            Vec::new(),
            Money::from_minor_units(0),
            "equity:aaa".to_owned(),
        )?;
        let result = FillStagedCommitRecordV1::new_envelope(
            "fill.0001".to_owned(),
            "acct-cash-1".to_owned(),
            generation()?,
            fixture.market.clone(),
            fixture.market,
            fixture.intent,
            fixture.proposal,
            None,
            fixture.ledger,
            Money::from_minor_units(0),
            "ledger-token.fill.0001".to_owned(),
            fixture.attribution,
            fixture.journal,
            fixture.policy,
            Some(evidence),
        )
        .map_err(|value| value.code());
        assert_eq!(result, Err(ApplicationErrorCode::Fill));
        Ok(())
    }

    #[test]
    fn record_envelope_rejects_fill_identity_mismatch() -> Result<(), Box<dyn std::error::Error>> {
        let fixture = fixture()?;
        let result = FillStagedCommitRecordV1::new_envelope(
            "fill.other".to_owned(),
            "acct-cash-1".to_owned(),
            generation()?,
            fixture.market.clone(),
            fixture.market,
            fixture.intent,
            fixture.proposal,
            None,
            fixture.ledger,
            Money::from_minor_units(0),
            "ledger-token.fill.0001".to_owned(),
            fixture.attribution,
            fixture.journal,
            fixture.policy,
            None,
        )
        .map_err(|value| value.code());
        assert_eq!(result, Err(ApplicationErrorCode::Fill));
        Ok(())
    }
}
