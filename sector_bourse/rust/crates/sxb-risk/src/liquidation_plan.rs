//! 保证金不足时的确定性强平计划与单批执行状态机。
//!
//! 计划创建只接受与风险快照逐标的一致、逐持仓保证金总量一致且带有持仓 owner 证据的候选。排序
//! 键在创建时冻结，批次数量同时受持仓剩余、最小交易单位、单批上限、当前 tick 预算和当日剩余
//! 预算约束。每次只准备一个待执行批次；调用方必须把批次交给成交执行器，再按稳定成交身份回报
//! 实际部分成交或无成交结果。已提交批次可通过稳定闭包身份终止余量，并永久消费批次序号。每个
//! 新批次必须绑定非倒退的风险 tick、保存代和变化后的快照哈希，并再次与计划剩余持仓对账。计划
//! 不读取价格、不生成成交、不修改账本、不形成债务，也不访问游戏或 UI。模块提供严格 canonical
//! 快照编解码，物理持久化、保存代绑定和跨 owner 恢复仍由 live runtime 负责。
//!
//! 本模块的 `Deficit` 不是单次负权益或单次预算不足的同义词。只有连续流动性停滞达到阈值，且
//! 调用方提供外部审计证据哈希后，计划才允许进入该终态。未提交批次可因新预算被显式丢弃并复用
//! 同一批次序号；已提交成交必须按批次序号和数量幂等校验，重复回报不得再次减少剩余数量。
//!
//! 最近修改：2026-12-08 13:57:45 +08:00

use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt::{Display, Formatter};

use sxb_types::{
    DomainError, GenerationId, Money, Quantity, RatePpm, MAX_QUANTITY_UNITS,
    RATE_PPM_UNIT_DENOMINATOR,
};

use crate::StockRiskSnapshotV1;

mod plan_snapshot;

pub use plan_snapshot::{
    decode_liquidation_plan_snapshot, decode_liquidation_plan_snapshot_binary,
    encode_liquidation_plan_snapshot, encode_liquidation_plan_snapshot_binary,
    LiquidationPlanSnapshotV1, LIQUIDATION_PLAN_SNAPSHOT_SCHEMA_VERSION,
};

/// 当前强平计划状态机的 schema 版本。
pub const LIQUIDATION_PLAN_SCHEMA_VERSION: u32 = 1;

/// 强平计划创建、推进或恢复契约的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationPlanErrorCode {
    /// 标识符为空、过长或包含不可见 ASCII 字符。
    InvalidIdentifier,
    /// 策略、目标比例或停滞阈值无效。
    InvalidPolicy,
    /// 计划状态不允许当前操作。
    InvalidPlanState,
    /// 数量为零、为负、超界或不符合交易单位。
    InvalidQuantity,
    /// 流动性预算缺失、重复或与计划 tick 不一致。
    InvalidBudget,
    /// 同一标的出现多个相互冲突的持仓方向。
    ConflictingCandidateDirection,
    /// 同一标的和批次身份重复出现。
    DuplicateCandidate,
    /// 候选持仓与风险快照的标的、方向或数量不一致。
    CandidatePositionMismatch,
    /// 候选保证金总量与风险快照不一致。
    CandidateMarginMismatch,
    /// 风险快照、状态代或 tick 早于计划已经观察到的证据。
    StaleRiskSnapshot,
    /// 成交回报的批次序号不是当前待执行批次。
    StaleBatchSequence,
    /// 当前没有待执行批次。
    MissingPendingBatch,
    /// 新输入与已准备但尚未提交的批次不兼容。
    PendingBatchMismatch,
    /// 同一成交身份被用于不同批次、数量或载荷。
    FillIdentityConflict,
    /// 同一余量闭包身份被用于不同批次、原因或数量。
    RemainderIdentityConflict,
    /// 连续停滞尚未达到进入缺口状态的阈值。
    StallsNotExhausted,
    /// 当前风险比例尚未达到计划的停止目标。
    TargetNotReached,
    /// 审计证据哈希不是规范的小写 SHA-256。
    InvalidEvidence,
    /// 持久化计划快照结构、派生字段或状态耦合无效。
    InvalidSnapshot,
    /// 受检算术发生溢出。
    Overflow,
    /// 本应闭合的内部公式没有闭合。
    ContractMismatch,
}

/// 强平计划或其输入的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LiquidationPlanError {
    code: LiquidationPlanErrorCode,
    field: &'static str,
}

impl LiquidationPlanError {
    const fn new(code: LiquidationPlanErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(self) -> LiquidationPlanErrorCode {
        self.code
    }

    /// 返回失败的字段或公式名。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }

    const fn overflow(field: &'static str) -> Self {
        Self::new(LiquidationPlanErrorCode::Overflow, field)
    }

    const fn contract(field: &'static str) -> Self {
        Self::new(LiquidationPlanErrorCode::ContractMismatch, field)
    }
}

impl Display for LiquidationPlanError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(
            formatter,
            "{:?} failure at field or formula {}",
            self.code, self.field
        )
    }
}

impl Error for LiquidationPlanError {}

impl From<DomainError> for LiquidationPlanError {
    fn from(failure: DomainError) -> Self {
        match failure {
            DomainError::OutOfRange { field } => {
                Self::new(LiquidationPlanErrorCode::InvalidQuantity, field)
            }
            DomainError::Overflow { operation } => {
                Self::new(LiquidationPlanErrorCode::Overflow, operation)
            }
        }
    }
}

/// 强平计划的生命周期状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationPlanStatusV1 {
    /// 计划已构造，尚未获准执行。
    Planned,
    /// 计划已获准准备批次。
    Approved,
    /// 已准备一个待执行批次，尚未收到成交回报。
    Executing,
    /// 至少一个批次已有成交，但仍有风险仓位或未达到目标。
    PartiallyFilled,
    /// 全部计划数量已成交，或风险降低目标已达到。
    Completed,
    /// 已用外部审计证据确认剩余风险无法通过可成交路径恢复。
    Deficit,
    /// 账本、身份或恢复证据不一致，计划停止自动推进。
    AbortedForAudit,
}

impl LiquidationPlanStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Planned => "PLANNED",
            Self::Approved => "APPROVED",
            Self::Executing => "EXECUTING",
            Self::PartiallyFilled => "PARTIALLY_FILLED",
            Self::Completed => "COMPLETED",
            Self::Deficit => "DEFICIT",
            Self::AbortedForAudit => "ABORTED_FOR_AUDIT",
        }
    }

    /// 判断计划是否仍可推进。
    #[must_use]
    pub const fn is_active(self) -> bool {
        matches!(
            self,
            Self::Planned | Self::Approved | Self::Executing | Self::PartiallyFilled
        )
    }
}

/// 创建强平计划的产品原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationPlanCauseV1 {
    /// 账户风险进入硬强平区间，只做恢复性减仓直到目标。
    MarginCall,
    /// 玩家明确请求分多个批次清空账户。
    UserFullLiquidation,
    /// 安全卸载要求清空金融义务。
    SafetyUnload,
}

impl LiquidationPlanCauseV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::MarginCall => "MARGIN_CALL",
            Self::UserFullLiquidation => "USER_FULL_LIQUIDATION",
            Self::SafetyUnload => "SAFETY_UNLOAD",
        }
    }

    /// 判断计划是否以全部剩余仓位为目标。
    #[must_use]
    pub const fn is_full_liquidation(self) -> bool {
        matches!(self, Self::UserFullLiquidation | Self::SafetyUnload)
    }
}

/// 单批强平订单的证券方向。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationSideV1 {
    /// 卖出多头持仓。
    SellLong,
    /// 买入回补空头持仓。
    BuyToCover,
}

impl LiquidationSideV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::SellLong => "SELL_LONG",
            Self::BuyToCover => "BUY_TO_COVER",
        }
    }
}

/// 计划级批次策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LiquidationPlanPolicyV1 {
    schema_version: u32,
    maximum_batch_quantity: Quantity,
    maximum_consecutive_stalls: u32,
}

/// 一次风险快照对应的不可变证据引用。
///
/// Rust 计划组件不能从 `StockRiskSnapshotV1` 重新计算上层状态哈希，因此本类型只校验证据形状、
/// tick 与快照一致，并强制后续批次使用单调前进的保存代。快照哈希的真实性必须由风险投影 owner
/// 在构造本证据前验证。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationRiskEvidenceV1 {
    as_of_tick: i64,
    state_generation: GenerationId,
    snapshot_hash: String,
}

impl LiquidationRiskEvidenceV1 {
    /// 创建与快照 tick、保存代和规范哈希绑定的风险证据。
    pub fn new(
        as_of_tick: i64,
        state_generation: GenerationId,
        snapshot_hash: String,
    ) -> Result<Self, LiquidationPlanError> {
        if as_of_tick < 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleRiskSnapshot,
                "riskEvidence.asOfTick",
            ));
        }
        Ok(Self {
            as_of_tick,
            state_generation,
            snapshot_hash: require_sha256(snapshot_hash, "riskEvidence.snapshotHash")?,
        })
    }

    /// 返回证据对应的风险 tick。
    #[must_use]
    pub const fn as_of_tick(&self) -> i64 {
        self.as_of_tick
    }

    /// 返回证据对应的保存代。
    #[must_use]
    pub const fn state_generation(&self) -> GenerationId {
        self.state_generation
    }

    /// 返回风险快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }
}

impl LiquidationPlanPolicyV1 {
    /// 创建已校验计划策略。
    pub fn new(
        maximum_batch_quantity: Quantity,
        maximum_consecutive_stalls: u32,
    ) -> Result<Self, LiquidationPlanError> {
        if maximum_batch_quantity.units() <= 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPolicy,
                "maximumBatchQuantity",
            ));
        }
        if maximum_consecutive_stalls == 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPolicy,
                "maximumConsecutiveStalls",
            ));
        }
        Ok(Self {
            schema_version: LIQUIDATION_PLAN_SCHEMA_VERSION,
            maximum_batch_quantity,
            maximum_consecutive_stalls,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(self) -> u32 {
        self.schema_version
    }

    /// 返回单批允许的最大数量。
    #[must_use]
    pub const fn maximum_batch_quantity(self) -> Quantity {
        self.maximum_batch_quantity
    }

    /// 返回进入人工审查前允许的连续零成交 tick 数。
    #[must_use]
    pub const fn maximum_consecutive_stalls(self) -> u32 {
        self.maximum_consecutive_stalls
    }
}

/// 用于强平评分的不可变风险贡献。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LiquidationRiskMetricsV1 {
    unrealized_loss: Money,
    stress_loss: Money,
    estimated_exit_cost: Money,
    accrued_borrow_fee: Money,
    recall_penalty: Money,
    gap_loss: Money,
    margin_deficit: Money,
    exit_cost_bps: sxb_types::RateBps,
}

impl LiquidationRiskMetricsV1 {
    /// 创建全部为非负风险贡献的评分输入。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        unrealized_loss: Money,
        stress_loss: Money,
        estimated_exit_cost: Money,
        accrued_borrow_fee: Money,
        recall_penalty: Money,
        gap_loss: Money,
        margin_deficit: Money,
        exit_cost_bps: sxb_types::RateBps,
    ) -> Result<Self, LiquidationPlanError> {
        for (label, amount) in [
            ("unrealizedLoss", unrealized_loss),
            ("stressLoss", stress_loss),
            ("estimatedExitCost", estimated_exit_cost),
            ("accruedBorrowFee", accrued_borrow_fee),
            ("recallPenalty", recall_penalty),
            ("gapLoss", gap_loss),
            ("marginDeficit", margin_deficit),
        ] {
            require_non_negative(amount, label)?;
        }
        if exit_cost_bps.minor_units() < 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPolicy,
                "exitCostBps",
            ));
        }
        Ok(Self {
            unrealized_loss,
            stress_loss,
            estimated_exit_cost,
            accrued_borrow_fee,
            recall_penalty,
            gap_loss,
            margin_deficit,
            exit_cost_bps,
        })
    }

    /// 返回风险分数分子中的显式损失与退出成本合计。
    pub fn risk_numerator(self) -> Result<Money, LiquidationPlanError> {
        [
            self.unrealized_loss,
            self.stress_loss,
            self.estimated_exit_cost,
            self.accrued_borrow_fee,
            self.recall_penalty,
        ]
        .into_iter()
        .try_fold(Money::zero(), money_add)
    }
}

/// 计划创建时冻结的优先级键。
#[derive(Clone, Debug, Eq, PartialEq)]
struct LiquidationPriorityKeyV1 {
    recalled_buy_in_rank: u8,
    margin_deficit: Money,
    risk_score_ppm: i64,
    gap_loss: Money,
    exit_cost_bps: sxb_types::RateBps,
    instrument_id: String,
    lot_id: String,
}

impl Ord for LiquidationPriorityKeyV1 {
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        other
            .recalled_buy_in_rank
            .cmp(&self.recalled_buy_in_rank)
            .then_with(|| {
                other
                    .margin_deficit
                    .minor_units()
                    .cmp(&self.margin_deficit.minor_units())
            })
            .then_with(|| other.risk_score_ppm.cmp(&self.risk_score_ppm))
            .then_with(|| {
                other
                    .gap_loss
                    .minor_units()
                    .cmp(&self.gap_loss.minor_units())
            })
            .then_with(|| {
                other
                    .exit_cost_bps
                    .minor_units()
                    .cmp(&self.exit_cost_bps.minor_units())
            })
            .then_with(|| self.instrument_id.cmp(&other.instrument_id))
            .then_with(|| self.lot_id.cmp(&other.lot_id))
    }
}

impl PartialOrd for LiquidationPriorityKeyV1 {
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct LiquidationEntryCandidateV1 {
    instrument_id: String,
    lot_id: String,
    position_evidence_hash: String,
    signed_units: i64,
    initial_margin: Money,
    maintenance_margin: Money,
    metrics: LiquidationRiskMetricsV1,
    recalled_buy_in: bool,
    risk_score_ppm: i64,
}

impl LiquidationEntryCandidateV1 {
    fn side(&self) -> LiquidationSideV1 {
        if self.signed_units > 0 {
            LiquidationSideV1::SellLong
        } else {
            LiquidationSideV1::BuyToCover
        }
    }

    fn absolute_units(&self) -> i64 {
        self.signed_units
            .unsigned_abs()
            .min(MAX_QUANTITY_UNITS as u64) as i64
    }

    fn priority_key(&self) -> LiquidationPriorityKeyV1 {
        LiquidationPriorityKeyV1 {
            recalled_buy_in_rank: u8::from(self.recalled_buy_in),
            margin_deficit: self.metrics.margin_deficit,
            risk_score_ppm: self.risk_score_ppm,
            gap_loss: self.metrics.gap_loss,
            exit_cost_bps: self.metrics.exit_cost_bps,
            instrument_id: self.instrument_id.clone(),
            lot_id: self.lot_id.clone(),
        }
    }

    fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, LiquidationPlanError> {
        Ok(Self {
            instrument_id: map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            lot_id: self.lot_id.clone(),
            position_evidence_hash: self.position_evidence_hash.clone(),
            signed_units: self.signed_units,
            initial_margin: self.initial_margin,
            maintenance_margin: self.maintenance_margin,
            metrics: self.metrics,
            recalled_buy_in: self.recalled_buy_in,
            risk_score_ppm: self.risk_score_ppm,
        })
    }
}

/// 单批强平候选及其冻结评分输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationCandidateV1 {
    entry: LiquidationEntryCandidateV1,
}

impl LiquidationCandidateV1 {
    /// 创建可参与同一计划排序的持仓批次候选。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        instrument_id: String,
        lot_id: String,
        signed_units: i64,
        initial_margin: Money,
        maintenance_margin: Money,
        metrics: LiquidationRiskMetricsV1,
        recalled_buy_in: bool,
        position_evidence_hash: String,
    ) -> Result<Self, LiquidationPlanError> {
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        let lot_id = require_identifier(lot_id, "lotId", 128)?;
        let position_evidence_hash =
            require_sha256(position_evidence_hash, "positionEvidenceHash")?;
        if signed_units == 0 || !(-MAX_QUANTITY_UNITS..=MAX_QUANTITY_UNITS).contains(&signed_units)
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidQuantity,
                "signedUnits",
            ));
        }
        if initial_margin.minor_units() <= 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidQuantity,
                "initialMargin",
            ));
        }
        if maintenance_margin.minor_units() < 0
            || maintenance_margin.minor_units() > initial_margin.minor_units()
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidQuantity,
                "maintenanceMargin",
            ));
        }
        let risk_numerator = metrics.risk_numerator()?.minor_units();
        let denominator = initial_margin.minor_units();
        let risk_score_ppm = risk_score_ppm(risk_numerator, denominator)?;
        Ok(Self {
            entry: LiquidationEntryCandidateV1 {
                instrument_id,
                lot_id,
                position_evidence_hash,
                signed_units,
                initial_margin,
                maintenance_margin,
                metrics,
                recalled_buy_in,
                risk_score_ppm,
            },
        })
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.entry.instrument_id
    }

    /// 返回持仓批次身份。
    #[must_use]
    pub fn lot_id(&self) -> &str {
        &self.entry.lot_id
    }

    /// 返回持仓 owner 签发的批次证据哈希。
    #[must_use]
    pub fn position_evidence_hash(&self) -> &str {
        &self.entry.position_evidence_hash
    }

    /// 返回有符号数量。
    #[must_use]
    pub const fn signed_units(&self) -> i64 {
        self.entry.signed_units
    }

    /// 返回该批次初始保证金。
    #[must_use]
    pub const fn initial_margin(&self) -> Money {
        self.entry.initial_margin
    }

    /// 返回该批次维持保证金。
    #[must_use]
    pub const fn maintenance_margin(&self) -> Money {
        self.entry.maintenance_margin
    }

    /// 返回量化为 ppm 的风险分数。
    #[must_use]
    pub const fn risk_score_ppm(&self) -> i64 {
        self.entry.risk_score_ppm
    }

    /// 返回批次应执行的方向。
    #[must_use]
    pub fn side(&self) -> LiquidationSideV1 {
        self.entry.side()
    }

    /// 返回借券是否已召回。
    #[must_use]
    pub const fn recalled_buy_in(&self) -> bool {
        self.entry.recalled_buy_in
    }

    /// 按公司目录股票主键映射重建强平候选，并保留冻结评分与批次身份。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, LiquidationPlanError> {
        Ok(Self {
            entry: self.entry.rekey_company_catalog(instrument_ids)?,
        })
    }
}

/// 单个标的在当前 tick 的冻结流动性预算。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LiquidationInstrumentBudgetV1 {
    lot_size: Quantity,
    remaining_tick_quantity: Quantity,
    remaining_day_quantity: Quantity,
}

impl LiquidationInstrumentBudgetV1 {
    /// 创建单标的流动性预算。
    pub fn new(
        lot_size: Quantity,
        remaining_tick_quantity: Quantity,
        remaining_day_quantity: Quantity,
    ) -> Result<Self, LiquidationPlanError> {
        if lot_size.units() <= 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidBudget,
                "lotSize",
            ));
        }
        Ok(Self {
            lot_size,
            remaining_tick_quantity,
            remaining_day_quantity,
        })
    }

    /// 返回最小交易单位。
    #[must_use]
    pub const fn lot_size(self) -> Quantity {
        self.lot_size
    }

    /// 返回当前 tick 尚可执行数量。
    #[must_use]
    pub const fn remaining_tick_quantity(self) -> Quantity {
        self.remaining_tick_quantity
    }

    /// 返回当日尚可执行数量。
    #[must_use]
    pub const fn remaining_day_quantity(self) -> Quantity {
        self.remaining_day_quantity
    }
}

/// 一次批次准备使用的不可变流动性快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationBudgetSnapshotV1 {
    tick: i64,
    snapshot_hash: String,
    budgets: Vec<(String, LiquidationInstrumentBudgetV1)>,
}

impl LiquidationBudgetSnapshotV1 {
    /// 创建按标的有序保存的流动性快照。
    pub fn new(
        tick: i64,
        snapshot_hash: String,
        mut budgets: Vec<(String, LiquidationInstrumentBudgetV1)>,
    ) -> Result<Self, LiquidationPlanError> {
        if tick < 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidBudget,
                "tick",
            ));
        }
        let snapshot_hash = require_budget_sha256(snapshot_hash, "snapshotHash")?;
        let mut instruments = BTreeSet::new();
        for (instrument_id, _) in &budgets {
            require_identifier(instrument_id.clone(), "budget.instrumentId", 128)?;
            if !instruments.insert(instrument_id.as_str()) {
                return Err(LiquidationPlanError::new(
                    LiquidationPlanErrorCode::InvalidBudget,
                    "budget.instrumentId",
                ));
            }
        }
        budgets.sort_by(|left, right| left.0.cmp(&right.0));
        Ok(Self {
            tick,
            snapshot_hash,
            budgets,
        })
    }

    /// 返回预算所属 tick。
    #[must_use]
    pub const fn tick(&self) -> i64 {
        self.tick
    }

    /// 返回预算快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }

    /// 返回单个标的预算。
    #[must_use]
    pub fn budget_for(&self, instrument_id: &str) -> Option<LiquidationInstrumentBudgetV1> {
        self.budgets
            .iter()
            .find_map(|(candidate, budget)| (candidate == instrument_id).then_some(*budget))
    }
}

/// 已准备但尚未提交的单个强平订单批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationBatchV1 {
    plan_id: String,
    account_id: String,
    batch_sequence: u64,
    tick: i64,
    instrument_id: String,
    lot_id: String,
    candidate_evidence_hash: String,
    side: LiquidationSideV1,
    quantity: Quantity,
    filled_quantity: i64,
    lot_size: Quantity,
    budget_snapshot_hash: String,
    risk_snapshot_hash: String,
    state_generation: GenerationId,
    priority_rank: u32,
}

impl LiquidationBatchV1 {
    /// 返回计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回计划内稳定的批次序号。
    #[must_use]
    pub const fn batch_sequence(&self) -> u64 {
        self.batch_sequence
    }

    /// 返回批次绑定的 tick。
    #[must_use]
    pub const fn tick(&self) -> i64 {
        self.tick
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回持仓批次身份。
    #[must_use]
    pub fn lot_id(&self) -> &str {
        &self.lot_id
    }

    /// 返回持仓批次证据哈希。
    #[must_use]
    pub fn candidate_evidence_hash(&self) -> &str {
        &self.candidate_evidence_hash
    }

    /// 返回交易方向。
    #[must_use]
    pub const fn side(&self) -> LiquidationSideV1 {
        self.side
    }

    /// 返回批准执行数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回当前批次已累计成交数量。
    #[must_use]
    pub const fn filled_quantity(&self) -> i64 {
        self.filled_quantity
    }

    /// 返回当前批次尚未成交数量。
    #[must_use]
    pub const fn remaining_quantity(&self) -> i64 {
        self.quantity.units().saturating_sub(self.filled_quantity)
    }

    /// 返回成交必须遵守的最小交易单位。
    #[must_use]
    pub const fn lot_size(&self) -> Quantity {
        self.lot_size
    }

    /// 返回批次绑定的预算快照哈希。
    #[must_use]
    pub fn budget_snapshot_hash(&self) -> &str {
        &self.budget_snapshot_hash
    }

    /// 返回批次准备时冻结的风险快照哈希。
    #[must_use]
    pub fn risk_snapshot_hash(&self) -> &str {
        &self.risk_snapshot_hash
    }

    /// 返回批次准备时冻结的保存代。
    #[must_use]
    pub const fn state_generation(&self) -> GenerationId {
        self.state_generation
    }

    /// 返回创建时的优先级名次。
    #[must_use]
    pub const fn priority_rank(&self) -> u32 {
        self.priority_rank
    }

    fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, LiquidationPlanError> {
        Ok(Self {
            plan_id: self.plan_id.clone(),
            account_id: self.account_id.clone(),
            batch_sequence: self.batch_sequence,
            tick: self.tick,
            instrument_id: map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            lot_id: self.lot_id.clone(),
            candidate_evidence_hash: self.candidate_evidence_hash.clone(),
            side: self.side,
            quantity: self.quantity,
            filled_quantity: self.filled_quantity,
            lot_size: self.lot_size,
            budget_snapshot_hash: self.budget_snapshot_hash.clone(),
            risk_snapshot_hash: self.risk_snapshot_hash.clone(),
            state_generation: self.state_generation,
            priority_rank: self.priority_rank,
        })
    }
}

/// 无法产生正成交数量时的稳定原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationStallReasonV1 {
    /// 当前标的没有预算条目。
    MissingInstrumentBudget,
    /// 持仓剩余数量小于最小交易单位。
    PositionBelowLotSize,
    /// 计划单批上限小于最小交易单位。
    BatchLimitBelowLotSize,
    /// 当前 tick 预算小于最小交易单位。
    TickBudgetExhausted,
    /// 当日剩余预算小于最小交易单位。
    DayBudgetExhausted,
}

impl LiquidationStallReasonV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::MissingInstrumentBudget => "MISSING_INSTRUMENT_BUDGET",
            Self::PositionBelowLotSize => "POSITION_BELOW_LOT_SIZE",
            Self::BatchLimitBelowLotSize => "BATCH_LIMIT_BELOW_LOT_SIZE",
            Self::TickBudgetExhausted => "TICK_BUDGET_EXHAUSTED",
            Self::DayBudgetExhausted => "DAY_BUDGET_EXHAUSTED",
        }
    }
}

/// 一次零成交批次尝试及当前停滞证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationStallV1 {
    tick: i64,
    instrument_id: String,
    lot_id: String,
    reason: LiquidationStallReasonV1,
    consecutive_stalls: u32,
    manual_review_required: bool,
}

impl LiquidationStallV1 {
    /// 返回停滞发生的 tick。
    #[must_use]
    pub const fn tick(&self) -> i64 {
        self.tick
    }

    /// 返回优先处理的标的。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回优先处理的持仓批次。
    #[must_use]
    pub fn lot_id(&self) -> &str {
        &self.lot_id
    }

    /// 返回零成交原因。
    #[must_use]
    pub const fn reason(&self) -> LiquidationStallReasonV1 {
        self.reason
    }

    /// 返回当前连续零成交 tick 数。
    #[must_use]
    pub const fn consecutive_stalls(&self) -> u32 {
        self.consecutive_stalls
    }

    /// 判断是否已达到人工审查阈值。
    #[must_use]
    pub const fn manual_review_required(&self) -> bool {
        self.manual_review_required
    }
}

/// 单次批次准备结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum LiquidationBatchDecisionV1 {
    /// 调用方应执行该批次，并在之后回报实际成交数量。
    Execute(Box<LiquidationBatchV1>),
    /// 恢复性风险计划已达到既定保证金目标。
    TargetReached,
    /// 全部计划数量已处理。
    Completed,
    /// 当前优先持仓无法形成正的最小交易单位批次。
    LiquidityStall(LiquidationStallV1),
}

/// 一次成交回报是否已经应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationFillStatusV1 {
    /// 首次收到该成交身份，计划剩余数量已更新。
    Applied,
    /// 同一成交身份和载荷已经应用，本次只返回原结果。
    Replayed,
}

/// 部分或完整成交回报的稳定结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationFillResultV1 {
    status: LiquidationFillStatusV1,
    batch_sequence: u64,
    applied_quantity: Quantity,
    batch_remaining_quantity: i64,
    plan_completed: bool,
}

impl LiquidationFillResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> LiquidationFillStatusV1 {
        self.status
    }

    /// 返回成交所属批次序号。
    #[must_use]
    pub const fn batch_sequence(&self) -> u64 {
        self.batch_sequence
    }

    /// 返回成交数量。
    #[must_use]
    pub const fn applied_quantity(&self) -> Quantity {
        self.applied_quantity
    }

    /// 返回该批次剩余数量。
    #[must_use]
    pub const fn batch_remaining_quantity(&self) -> i64 {
        self.batch_remaining_quantity
    }

    /// 判断计划是否已经完成。
    #[must_use]
    pub const fn plan_completed(&self) -> bool {
        self.plan_completed
    }
}

/// 已提交批次的剩余数量关闭原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationRemainderCloseReasonV1 {
    /// 风险已经恢复到计划目标，不再执行余量。
    TargetReached,
    /// 当前 tick 或当日流动性无法继续执行余量。
    LiquidityStall,
    /// 订单余量按交易日规则过期。
    Expired,
    /// 玩家或风险策略明确撤销余量。
    UserCancelled,
    /// 风险确认、风险价或运行前置条件暂时失效。
    RiskGate,
}

impl LiquidationRemainderCloseReasonV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::TargetReached => "TARGET_REACHED",
            Self::LiquidityStall => "LIQUIDITY_STALL",
            Self::Expired => "EXPIRED",
            Self::UserCancelled => "USER_CANCELLED",
            Self::RiskGate => "RISK_GATE",
        }
    }

    const fn counts_as_liquidity_stall(self) -> bool {
        matches!(self, Self::LiquidityStall)
    }
}

/// 剩余批次关闭结果是否为首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationRemainderCloseStatusV1 {
    /// 余量已经关闭。
    Closed,
    /// 同一闭包身份和载荷已经处理，本次只返回原结果。
    Replayed,
}

/// 已提交批次余量关闭的稳定结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationRemainderCloseResultV1 {
    status: LiquidationRemainderCloseStatusV1,
    batch_sequence: u64,
    reason: LiquidationRemainderCloseReasonV1,
    cancelled_quantity: i64,
    consecutive_stalls: u32,
    manual_review_required: bool,
}

impl LiquidationRemainderCloseResultV1 {
    /// 返回关闭应用状态。
    #[must_use]
    pub const fn status(&self) -> LiquidationRemainderCloseStatusV1 {
        self.status
    }

    /// 返回所属批次序号。
    #[must_use]
    pub const fn batch_sequence(&self) -> u64 {
        self.batch_sequence
    }

    /// 返回关闭原因。
    #[must_use]
    pub const fn reason(&self) -> LiquidationRemainderCloseReasonV1 {
        self.reason
    }

    /// 返回不再执行的批次余量。
    #[must_use]
    pub const fn cancelled_quantity(&self) -> i64 {
        self.cancelled_quantity
    }

    /// 返回关闭后的连续停滞 tick 数。
    #[must_use]
    pub const fn consecutive_stalls(&self) -> u32 {
        self.consecutive_stalls
    }

    /// 判断是否已达到人工审查阈值。
    #[must_use]
    pub const fn manual_review_required(&self) -> bool {
        self.manual_review_required
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct LiquidationAppliedFillV1 {
    batch_sequence: u64,
    quantity: Quantity,
    result: LiquidationFillResultV1,
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct LiquidationBatchClosureV1 {
    batch_sequence: u64,
    reason: LiquidationRemainderCloseReasonV1,
    cancelled_quantity: i64,
    result: LiquidationRemainderCloseResultV1,
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct LiquidationEntryV1 {
    candidate: LiquidationEntryCandidateV1,
    remaining_units: i64,
}

impl LiquidationEntryV1 {
    fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, LiquidationPlanError> {
        Ok(Self {
            candidate: self.candidate.rekey_company_catalog(instrument_ids)?,
            remaining_units: self.remaining_units,
        })
    }
}

/// 可持久化前身的确定性强平计划状态机。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationPlanV1 {
    schema_version: u32,
    plan_id: String,
    account_id: String,
    trigger_tick: i64,
    cause: LiquidationPlanCauseV1,
    target_margin_ratio: RatePpm,
    risk_policy_id: String,
    policy: LiquidationPlanPolicyV1,
    status: LiquidationPlanStatusV1,
    last_risk_evidence: LiquidationRiskEvidenceV1,
    entries: Vec<LiquidationEntryV1>,
    pending_batch: Option<LiquidationBatchV1>,
    applied_fills: BTreeMap<String, LiquidationAppliedFillV1>,
    closed_batches: BTreeMap<String, LiquidationBatchClosureV1>,
    next_batch_sequence: u64,
    consecutive_stalls: u32,
    last_stall_tick: Option<i64>,
    last_fill_tick: Option<i64>,
    has_committed_fill: bool,
    fill_evidence_refresh_required: bool,
    terminal_evidence_hash: Option<String>,
}

impl LiquidationPlanV1 {
    /// 按公司目录股票主键映射重建计划候选与待执行批次，并复核完整计划闭包。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, LiquidationPlanError> {
        let mut entries = Vec::with_capacity(self.entries.len());
        for entry in &self.entries {
            entries.push(entry.rekey_company_catalog(instrument_ids)?);
        }
        let pending_batch = self
            .pending_batch
            .as_ref()
            .map(|batch| batch.rekey_company_catalog(instrument_ids))
            .transpose()?;
        let mapped = Self {
            schema_version: self.schema_version,
            plan_id: self.plan_id.clone(),
            account_id: self.account_id.clone(),
            trigger_tick: self.trigger_tick,
            cause: self.cause,
            target_margin_ratio: self.target_margin_ratio,
            risk_policy_id: self.risk_policy_id.clone(),
            policy: self.policy,
            status: self.status,
            last_risk_evidence: self.last_risk_evidence.clone(),
            entries,
            pending_batch,
            applied_fills: self.applied_fills.clone(),
            closed_batches: self.closed_batches.clone(),
            next_batch_sequence: self.next_batch_sequence,
            consecutive_stalls: self.consecutive_stalls,
            last_stall_tick: self.last_stall_tick,
            last_fill_tick: self.last_fill_tick,
            has_committed_fill: self.has_committed_fill,
            fill_evidence_refresh_required: self.fill_evidence_refresh_required,
            terminal_evidence_hash: self.terminal_evidence_hash.clone(),
        };
        let _ = LiquidationPlanSnapshotV1::new(mapped.clone())?;
        Ok(mapped)
    }

    /// 从完整风险快照和同源候选创建计划。
    pub fn new(
        plan_id: String,
        account_id: String,
        cause: LiquidationPlanCauseV1,
        snapshot: &StockRiskSnapshotV1,
        risk_evidence: LiquidationRiskEvidenceV1,
        candidates: Vec<LiquidationCandidateV1>,
        policy: LiquidationPlanPolicyV1,
    ) -> Result<Self, LiquidationPlanError> {
        let plan_id = require_identifier(plan_id, "planId", 96)?;
        let account_id = require_identifier(account_id, "accountId", 64)?;
        if account_id != snapshot.account_id() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::CandidatePositionMismatch,
                "accountId",
            ));
        }
        if risk_evidence.as_of_tick != snapshot.as_of_tick() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleRiskSnapshot,
                "riskEvidence.asOfTick",
            ));
        }
        if cause == LiquidationPlanCauseV1::MarginCall && !snapshot.requires_liquidation() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "snapshot.status",
            ));
        }
        if snapshot.positions().is_empty() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "snapshot.positions",
            ));
        }
        if candidates.is_empty() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::CandidatePositionMismatch,
                "candidates",
            ));
        }

        let mut identities = BTreeSet::new();
        let mut signed_by_instrument = BTreeMap::<String, i128>::new();
        let mut candidate_signs = BTreeMap::<String, bool>::new();
        let mut initial_margin = Money::zero();
        let mut maintenance_margin = Money::zero();
        let mut entries = Vec::with_capacity(candidates.len());
        for candidate in candidates {
            let identity = (
                candidate.entry.instrument_id.clone(),
                candidate.entry.lot_id.clone(),
            );
            if !identities.insert(identity) {
                return Err(LiquidationPlanError::new(
                    LiquidationPlanErrorCode::DuplicateCandidate,
                    "instrumentId+lotId",
                ));
            }
            let positive = candidate.entry.signed_units > 0;
            if candidate_signs
                .insert(candidate.entry.instrument_id.clone(), positive)
                .is_some_and(|previous| previous != positive)
            {
                return Err(LiquidationPlanError::new(
                    LiquidationPlanErrorCode::ConflictingCandidateDirection,
                    "candidate.direction",
                ));
            }
            let instrument_total = signed_by_instrument
                .entry(candidate.entry.instrument_id.clone())
                .or_insert(0);
            *instrument_total = instrument_total
                .checked_add(i128::from(candidate.entry.signed_units))
                .ok_or_else(|| LiquidationPlanError::overflow("candidate.signedUnits"))?;
            initial_margin = money_add(initial_margin, candidate.entry.initial_margin)?;
            maintenance_margin = money_add(maintenance_margin, candidate.entry.maintenance_margin)?;
            entries.push(LiquidationEntryV1 {
                remaining_units: candidate.entry.absolute_units(),
                candidate: candidate.entry,
            });
        }

        if initial_margin != snapshot.initial_margin()
            || maintenance_margin != snapshot.maintenance_margin()
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::CandidateMarginMismatch,
                "candidate.marginTotals",
            ));
        }
        for position in snapshot.positions() {
            let expected = i128::from(position.signed_units());
            let actual = signed_by_instrument
                .get(position.instrument_id())
                .copied()
                .ok_or_else(|| {
                    LiquidationPlanError::new(
                        LiquidationPlanErrorCode::CandidatePositionMismatch,
                        "candidate.instrumentId",
                    )
                })?;
            if actual != expected {
                return Err(LiquidationPlanError::new(
                    LiquidationPlanErrorCode::CandidatePositionMismatch,
                    "candidate.signedUnits",
                ));
            }
        }
        if signed_by_instrument.len() != snapshot.positions().len() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::CandidatePositionMismatch,
                "candidate.instrumentId",
            ));
        }
        entries.sort_by(|left, right| {
            left.candidate
                .priority_key()
                .cmp(&right.candidate.priority_key())
        });

        Ok(Self {
            schema_version: LIQUIDATION_PLAN_SCHEMA_VERSION,
            plan_id,
            account_id,
            trigger_tick: snapshot.as_of_tick(),
            cause,
            target_margin_ratio: snapshot.policy().liquidation_target_margin_rate(),
            risk_policy_id: snapshot.policy().policy_id().to_owned(),
            policy,
            status: LiquidationPlanStatusV1::Planned,
            last_risk_evidence: risk_evidence,
            entries,
            pending_batch: None,
            applied_fills: BTreeMap::new(),
            closed_batches: BTreeMap::new(),
            next_batch_sequence: 0,
            consecutive_stalls: 0,
            last_stall_tick: None,
            last_fill_tick: None,
            has_committed_fill: false,
            fill_evidence_refresh_required: false,
            terminal_evidence_hash: None,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回触发 tick。
    #[must_use]
    pub const fn trigger_tick(&self) -> i64 {
        self.trigger_tick
    }

    /// 返回计划原因。
    #[must_use]
    pub const fn cause(&self) -> LiquidationPlanCauseV1 {
        self.cause
    }

    /// 返回冻结的风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回最近一次接受的风险证据。
    #[must_use]
    pub const fn last_risk_evidence(&self) -> &LiquidationRiskEvidenceV1 {
        &self.last_risk_evidence
    }

    /// 返回冻结的保证金比例停止目标。
    #[must_use]
    pub const fn target_margin_ratio(&self) -> RatePpm {
        self.target_margin_ratio
    }

    /// 返回计划策略。
    #[must_use]
    pub const fn policy(&self) -> LiquidationPlanPolicyV1 {
        self.policy
    }

    /// 返回当前状态。
    #[must_use]
    pub const fn status(&self) -> LiquidationPlanStatusV1 {
        self.status
    }

    /// 返回当前待执行批次。
    #[must_use]
    pub const fn pending_batch(&self) -> Option<&LiquidationBatchV1> {
        self.pending_batch.as_ref()
    }

    /// 返回下一个尚未消费的批次序号。
    #[must_use]
    pub const fn next_batch_sequence(&self) -> u64 {
        self.next_batch_sequence
    }

    /// 返回当前连续流动性停滞 tick 数。
    #[must_use]
    pub const fn consecutive_stalls(&self) -> u32 {
        self.consecutive_stalls
    }

    /// 判断指定成交身份是否已经计入计划。
    #[must_use]
    pub fn has_applied_fill(&self, fill_id: &str) -> bool {
        self.applied_fills.contains_key(fill_id)
    }

    /// 在最新风险证据证明恢复目标已达到或已无剩余仓位时结束计划。
    ///
    /// 调用前必须关闭或完成当前待执行批次。方法会更新冻结的最后风险证据，但不会修改账本、订单或
    /// 持仓；风险快照身份、tick 和策略必须与计划一致。
    pub fn complete_if_target_reached(
        &mut self,
        snapshot: &StockRiskSnapshotV1,
        risk_evidence: &LiquidationRiskEvidenceV1,
    ) -> Result<bool, LiquidationPlanError> {
        if self.pending_batch.is_some() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.pendingBatch.complete",
            ));
        }
        if !matches!(
            self.status,
            LiquidationPlanStatusV1::Approved
                | LiquidationPlanStatusV1::Executing
                | LiquidationPlanStatusV1::PartiallyFilled
        ) {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.status.complete",
            ));
        }
        if snapshot.account_id() != self.account_id
            || snapshot.policy().policy_id() != self.risk_policy_id
            || snapshot.as_of_tick() != risk_evidence.as_of_tick()
            || snapshot.as_of_tick() < self.last_risk_evidence.as_of_tick()
            || risk_evidence.state_generation() < self.last_risk_evidence.state_generation()
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleRiskSnapshot,
                "plan.complete.evidence",
            ));
        }
        self.validate_snapshot_positions(snapshot)?;
        self.last_risk_evidence = risk_evidence.clone();
        self.fill_evidence_refresh_required = false;
        let target_reached = !self.cause.is_full_liquidation()
            && snapshot
                .margin_ratio_ppm()
                .is_some_and(|ratio| ratio >= self.target_margin_ratio.ppm());
        let positions_completed = !self.has_remaining_positions();
        if target_reached || positions_completed {
            self.status = LiquidationPlanStatusV1::Completed;
            Ok(true)
        } else {
            Ok(false)
        }
    }

    /// 判断是否已经需要人工或风险策略审查。
    #[must_use]
    pub fn manual_review_required(&self) -> bool {
        self.consecutive_stalls >= self.policy.maximum_consecutive_stalls
    }

    /// 返回终态审计证据哈希。
    #[must_use]
    pub fn terminal_evidence_hash(&self) -> Option<&str> {
        self.terminal_evidence_hash.as_deref()
    }

    /// 判断是否仍有待处理候选。
    #[must_use]
    pub fn has_remaining_positions(&self) -> bool {
        self.entries.iter().any(|entry| entry.remaining_units > 0)
    }

    /// 返回单个标的尚未处理的数量。
    pub fn remaining_units_for_instrument(
        &self,
        instrument_id: &str,
    ) -> Result<Quantity, LiquidationPlanError> {
        let total = self
            .entries
            .iter()
            .filter(|entry| entry.candidate.instrument_id == instrument_id)
            .try_fold(0i64, |sum, entry| {
                sum.checked_add(entry.remaining_units).ok_or_else(|| {
                    LiquidationPlanError::overflow("plan.remainingUnitsForInstrument")
                })
            })?;
        Quantity::from_units(total).map_err(Into::into)
    }

    /// 把计划从 `PLANNED` 推进到 `APPROVED`。
    pub fn approve(&mut self) -> Result<(), LiquidationPlanError> {
        match self.status {
            LiquidationPlanStatusV1::Planned => {
                self.status = LiquidationPlanStatusV1::Approved;
                Ok(())
            }
            LiquidationPlanStatusV1::Approved => Ok(()),
            _ => Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.status.approve",
            )),
        }
    }

    /// 基于当前风险快照和流动性预算准备一个批次。
    ///
    /// 如果同一 tick 和同一预算哈希的批次已经准备但尚未提交，重复调用返回同一批次。预算或
    /// tick 改变时拒绝覆盖，调用方必须先显式丢弃旧的未提交批次。
    pub fn prepare_batch(
        &mut self,
        snapshot: &StockRiskSnapshotV1,
        budget: &LiquidationBudgetSnapshotV1,
        risk_evidence: &LiquidationRiskEvidenceV1,
    ) -> Result<LiquidationBatchDecisionV1, LiquidationPlanError> {
        self.require_snapshot_context(snapshot, budget, risk_evidence)?;
        if !matches!(
            self.status,
            LiquidationPlanStatusV1::Approved
                | LiquidationPlanStatusV1::Executing
                | LiquidationPlanStatusV1::PartiallyFilled
        ) {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.status.prepareBatch",
            ));
        }
        if let Some(pending) = &self.pending_batch {
            if pending.tick != budget.tick()
                || pending.budget_snapshot_hash != budget.snapshot_hash
                || pending.risk_snapshot_hash != risk_evidence.snapshot_hash
                || pending.state_generation != risk_evidence.state_generation
            {
                return Err(LiquidationPlanError::new(
                    LiquidationPlanErrorCode::PendingBatchMismatch,
                    "pendingBatch.evidence",
                ));
            }
            return Ok(LiquidationBatchDecisionV1::Execute(Box::new(
                pending.clone(),
            )));
        }
        if self.fill_evidence_refresh_required
            && risk_evidence.snapshot_hash == self.last_risk_evidence.snapshot_hash
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleRiskSnapshot,
                "riskEvidence.afterFill",
            ));
        }
        self.validate_snapshot_positions(snapshot)?;
        self.last_risk_evidence = risk_evidence.clone();
        self.fill_evidence_refresh_required = false;

        if !self.cause.is_full_liquidation()
            && snapshot
                .margin_ratio_ppm()
                .is_some_and(|ratio| ratio >= self.target_margin_ratio.ppm())
        {
            self.status = LiquidationPlanStatusV1::Completed;
            return Ok(LiquidationBatchDecisionV1::TargetReached);
        }
        if !self.has_remaining_positions() {
            self.status = LiquidationPlanStatusV1::Completed;
            return Ok(LiquidationBatchDecisionV1::Completed);
        }

        let mut first_stall = None;
        for (priority_rank, entry) in self.entries.iter().enumerate() {
            if entry.remaining_units == 0 {
                continue;
            }
            let Some(instrument_budget) = budget.budget_for(&entry.candidate.instrument_id) else {
                first_stall.get_or_insert((
                    priority_rank,
                    LiquidationStallReasonV1::MissingInstrumentBudget,
                ));
                continue;
            };
            let lot_size = instrument_budget.lot_size.units();
            let reason = if entry.remaining_units < lot_size {
                Some(LiquidationStallReasonV1::PositionBelowLotSize)
            } else if self.policy.maximum_batch_quantity.units() < lot_size {
                Some(LiquidationStallReasonV1::BatchLimitBelowLotSize)
            } else if instrument_budget.remaining_tick_quantity.units() < lot_size {
                Some(LiquidationStallReasonV1::TickBudgetExhausted)
            } else if instrument_budget.remaining_day_quantity.units() < lot_size {
                Some(LiquidationStallReasonV1::DayBudgetExhausted)
            } else {
                None
            };
            if let Some(reason) = reason {
                first_stall.get_or_insert((priority_rank, reason));
                continue;
            }

            let raw_quantity = entry
                .remaining_units
                .min(self.policy.maximum_batch_quantity.units())
                .min(instrument_budget.remaining_tick_quantity.units())
                .min(instrument_budget.remaining_day_quantity.units());
            let remainder = raw_quantity.checked_rem(lot_size).ok_or_else(|| {
                LiquidationPlanError::contract("plan.executableQuantity.remainder")
            })?;
            let executable_units = raw_quantity
                .checked_sub(remainder)
                .ok_or_else(|| LiquidationPlanError::overflow("plan.executableQuantity"))?;
            if executable_units <= 0 {
                first_stall
                    .get_or_insert((priority_rank, LiquidationStallReasonV1::TickBudgetExhausted));
                continue;
            }

            let batch = LiquidationBatchV1 {
                plan_id: self.plan_id.clone(),
                account_id: self.account_id.clone(),
                batch_sequence: self.next_batch_sequence,
                tick: snapshot.as_of_tick(),
                instrument_id: entry.candidate.instrument_id.clone(),
                lot_id: entry.candidate.lot_id.clone(),
                candidate_evidence_hash: entry.candidate.position_evidence_hash.clone(),
                side: entry.candidate.side(),
                quantity: Quantity::from_units(executable_units)?,
                filled_quantity: 0,
                lot_size: instrument_budget.lot_size,
                budget_snapshot_hash: budget.snapshot_hash.clone(),
                risk_snapshot_hash: risk_evidence.snapshot_hash.clone(),
                state_generation: risk_evidence.state_generation,
                priority_rank: u32::try_from(priority_rank)
                    .map_err(|_| LiquidationPlanError::overflow("plan.priorityRank"))?,
            };
            self.pending_batch = Some(batch.clone());
            self.status = if self.has_committed_fill {
                LiquidationPlanStatusV1::PartiallyFilled
            } else {
                LiquidationPlanStatusV1::Executing
            };
            return Ok(LiquidationBatchDecisionV1::Execute(Box::new(batch)));
        }
        let (priority_rank, reason) =
            first_stall.ok_or_else(|| LiquidationPlanError::contract("plan.stallDecision"))?;
        self.stall(snapshot.as_of_tick(), priority_rank, reason)
    }

    /// 丢弃尚未提交的批次，使下一次准备可以复用原批次序号和刷新后的预算。
    pub fn discard_pending_batch(
        &mut self,
        expected_sequence: u64,
    ) -> Result<(), LiquidationPlanError> {
        let Some(pending) = &self.pending_batch else {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::MissingPendingBatch,
                "pendingBatch",
            ));
        };
        if pending.batch_sequence != expected_sequence {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleBatchSequence,
                "pendingBatch.batchSequence",
            ));
        }
        if pending.filled_quantity > 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "pendingBatch.filledQuantity",
            ));
        }
        self.pending_batch = None;
        self.status = if self.has_committed_fill {
            LiquidationPlanStatusV1::PartiallyFilled
        } else {
            LiquidationPlanStatusV1::Approved
        };
        Ok(())
    }

    /// 回报待执行批次的可能部分成交数量。
    ///
    /// 同一订单可以按稳定成交身份连续回报多次；批次只有在批准数量全部成交后才释放序号。相同
    /// 身份、批次和数量返回原结果，冲突载荷拒绝。本方法只更新计划剩余数量；账本、订单余量和
    /// 成交记录仍由各自 owner 在同一事务中提交。
    pub fn record_fill(
        &mut self,
        batch_sequence: u64,
        fill_id: String,
        filled_quantity: Quantity,
    ) -> Result<LiquidationFillResultV1, LiquidationPlanError> {
        let fill_id = require_identifier(fill_id, "fillId", 128)?;
        if let Some(previous) = self.applied_fills.get(&fill_id) {
            if previous.batch_sequence == batch_sequence && previous.quantity == filled_quantity {
                let mut result = previous.result.clone();
                result.status = LiquidationFillStatusV1::Replayed;
                return Ok(result);
            }
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::FillIdentityConflict,
                "fillId",
            ));
        }
        let Some(pending) = self.pending_batch.clone() else {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::MissingPendingBatch,
                "pendingBatch",
            ));
        };
        if pending.batch_sequence != batch_sequence {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleBatchSequence,
                "pendingBatch.batchSequence",
            ));
        }
        let filled = filled_quantity.units();
        if filled <= 0
            || filled > pending.remaining_quantity()
            || filled
                .checked_rem(pending.lot_size.units())
                .is_none_or(|value| value != 0)
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidQuantity,
                "filledQuantity",
            ));
        }
        let will_finalize_batch = filled == pending.remaining_quantity();
        let next_batch_sequence = if will_finalize_batch {
            self.next_batch_sequence
                .checked_add(1)
                .ok_or_else(|| LiquidationPlanError::overflow("plan.nextBatchSequence"))?
        } else {
            self.next_batch_sequence
        };
        let pending_filled_quantity = pending
            .filled_quantity
            .checked_add(filled)
            .ok_or_else(|| LiquidationPlanError::overflow("pendingBatch.filledQuantity"))?;
        let entry = self
            .entries
            .iter_mut()
            .find(|entry| {
                entry.candidate.instrument_id == pending.instrument_id
                    && entry.candidate.lot_id == pending.lot_id
            })
            .ok_or_else(|| {
                LiquidationPlanError::new(
                    LiquidationPlanErrorCode::ContractMismatch,
                    "pendingBatch.entry",
                )
            })?;
        if filled > entry.remaining_units {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidQuantity,
                "entry.remainingUnits",
            ));
        }
        entry.remaining_units = entry
            .remaining_units
            .checked_sub(filled)
            .ok_or_else(|| LiquidationPlanError::overflow("entry.remainingUnits"))?;
        let mut pending = pending;
        pending.filled_quantity = pending_filled_quantity;
        let fill_tick = pending.tick;
        let batch_remaining_quantity = pending.remaining_quantity();
        if batch_remaining_quantity == 0 {
            self.pending_batch = None;
            self.next_batch_sequence = next_batch_sequence;
        } else {
            self.pending_batch = Some(pending);
        }
        self.consecutive_stalls = 0;
        self.last_stall_tick = None;
        self.last_fill_tick = Some(fill_tick);
        self.has_committed_fill = true;
        self.fill_evidence_refresh_required = true;
        let plan_completed = !self.has_remaining_positions();
        self.status = if plan_completed {
            LiquidationPlanStatusV1::Completed
        } else {
            LiquidationPlanStatusV1::PartiallyFilled
        };
        let result = LiquidationFillResultV1 {
            status: LiquidationFillStatusV1::Applied,
            batch_sequence,
            applied_quantity: filled_quantity,
            batch_remaining_quantity,
            plan_completed,
        };
        self.applied_fills.insert(
            fill_id,
            LiquidationAppliedFillV1 {
                batch_sequence,
                quantity: filled_quantity,
                result: result.clone(),
            },
        );
        Ok(result)
    }

    /// 关闭已提交批次中尚未成交的余量。
    ///
    /// 该操作与“丢弃未提交批次”不同：它会永久消费当前批次序号，避免迟到成交落到新批次，并
    /// 要求之后使用新的风险快照证据。闭包身份相同且载荷一致时返回原结果。风险目标是否真正达到
    /// 仍由下一次批次准备使用新风险快照验证。
    pub fn close_pending_remainder(
        &mut self,
        expected_batch_sequence: u64,
        closure_id: String,
        reason: LiquidationRemainderCloseReasonV1,
    ) -> Result<LiquidationRemainderCloseResultV1, LiquidationPlanError> {
        let closure_id = require_identifier(closure_id, "closureId", 128)?;
        if let Some(previous) = self.closed_batches.get(&closure_id) {
            if previous.batch_sequence == expected_batch_sequence && previous.reason == reason {
                let mut result = previous.result.clone();
                result.status = LiquidationRemainderCloseStatusV1::Replayed;
                return Ok(result);
            }
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::RemainderIdentityConflict,
                "closureId",
            ));
        }
        let Some(pending) = self.pending_batch.clone() else {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::MissingPendingBatch,
                "pendingBatch.closeRemainder",
            ));
        };
        if pending.batch_sequence != expected_batch_sequence {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleBatchSequence,
                "pendingBatch.closeRemainder.batchSequence",
            ));
        }
        let cancelled_quantity = pending.remaining_quantity();
        if cancelled_quantity <= 0 {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidQuantity,
                "pendingBatch.remainingQuantity",
            ));
        }
        let next_batch_sequence = self
            .next_batch_sequence
            .checked_add(1)
            .ok_or_else(|| LiquidationPlanError::overflow("plan.nextBatchSequence"))?;
        let next_stall_count = self.preview_stall_count(pending.tick)?;
        self.pending_batch = None;
        self.next_batch_sequence = next_batch_sequence;
        self.fill_evidence_refresh_required = true;
        if reason.counts_as_liquidity_stall() {
            self.commit_stall_tick(pending.tick, next_stall_count);
        }
        self.status = if self.has_committed_fill {
            LiquidationPlanStatusV1::PartiallyFilled
        } else {
            LiquidationPlanStatusV1::Executing
        };
        let result = LiquidationRemainderCloseResultV1 {
            status: LiquidationRemainderCloseStatusV1::Closed,
            batch_sequence: pending.batch_sequence,
            reason,
            cancelled_quantity,
            consecutive_stalls: self.consecutive_stalls,
            manual_review_required: self.manual_review_required(),
        };
        self.closed_batches.insert(
            closure_id,
            LiquidationBatchClosureV1 {
                batch_sequence: pending.batch_sequence,
                reason,
                cancelled_quantity,
                result: result.clone(),
            },
        );
        Ok(result)
    }

    /// 用外部审计证据把已达到停滞阈值的计划关闭为缺口终态。
    pub fn conclude_deficit(&mut self, evidence_hash: String) -> Result<(), LiquidationPlanError> {
        if self.pending_batch.is_some() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.pendingBatch.deficit",
            ));
        }
        if !self.has_remaining_positions() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.remainingQuantity.deficit",
            ));
        }
        if !matches!(
            self.status,
            LiquidationPlanStatusV1::Executing | LiquidationPlanStatusV1::PartiallyFilled
        ) {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.status.deficit",
            ));
        }
        if !self.manual_review_required() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StallsNotExhausted,
                "plan.consecutiveStalls",
            ));
        }
        let evidence_hash = require_sha256(evidence_hash, "deficitEvidenceHash")?;
        self.status = LiquidationPlanStatusV1::Deficit;
        self.terminal_evidence_hash = Some(evidence_hash);
        Ok(())
    }

    /// 用外部审计证据停止自动推进。
    pub fn abort_for_audit(&mut self, evidence_hash: String) -> Result<(), LiquidationPlanError> {
        if matches!(
            self.status,
            LiquidationPlanStatusV1::Completed
                | LiquidationPlanStatusV1::Deficit
                | LiquidationPlanStatusV1::AbortedForAudit
        ) {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "plan.status.abort",
            ));
        }
        let evidence_hash = require_sha256(evidence_hash, "auditEvidenceHash")?;
        self.pending_batch = None;
        self.status = LiquidationPlanStatusV1::AbortedForAudit;
        self.terminal_evidence_hash = Some(evidence_hash);
        Ok(())
    }

    fn require_snapshot_context(
        &self,
        snapshot: &StockRiskSnapshotV1,
        budget: &LiquidationBudgetSnapshotV1,
        risk_evidence: &LiquidationRiskEvidenceV1,
    ) -> Result<(), LiquidationPlanError> {
        if snapshot.account_id() != self.account_id
            || snapshot.policy().policy_id() != self.risk_policy_id
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidPlanState,
                "snapshot.identity",
            ));
        }
        if snapshot.as_of_tick() != risk_evidence.as_of_tick {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleRiskSnapshot,
                "riskEvidence.asOfTick",
            ));
        }
        if snapshot.as_of_tick() < self.trigger_tick
            || risk_evidence.as_of_tick < self.last_risk_evidence.as_of_tick
            || risk_evidence.state_generation < self.last_risk_evidence.state_generation
        {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleRiskSnapshot,
                "riskEvidence.order",
            ));
        }
        if snapshot.as_of_tick() != budget.tick() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::InvalidBudget,
                "budget.tick",
            ));
        }
        Ok(())
    }

    fn validate_snapshot_positions(
        &self,
        snapshot: &StockRiskSnapshotV1,
    ) -> Result<(), LiquidationPlanError> {
        let mut planned = BTreeMap::<String, i128>::new();
        for entry in self
            .entries
            .iter()
            .filter(|entry| entry.remaining_units > 0)
        {
            let signed = if entry.candidate.signed_units > 0 {
                i128::from(entry.remaining_units)
            } else {
                i128::from(entry.remaining_units)
                    .checked_neg()
                    .ok_or_else(|| LiquidationPlanError::overflow("plan.positionSign"))?
            };
            let total = planned
                .entry(entry.candidate.instrument_id.clone())
                .or_insert(0);
            *total = total
                .checked_add(signed)
                .ok_or_else(|| LiquidationPlanError::overflow("plan.positionTotals"))?;
        }
        if planned.len() != snapshot.positions().len() {
            return Err(LiquidationPlanError::new(
                LiquidationPlanErrorCode::StaleRiskSnapshot,
                "riskSnapshot.positionCount",
            ));
        }
        for position in snapshot.positions() {
            if planned.get(position.instrument_id()).copied()
                != Some(i128::from(position.signed_units()))
            {
                return Err(LiquidationPlanError::new(
                    LiquidationPlanErrorCode::StaleRiskSnapshot,
                    "riskSnapshot.positionTotals",
                ));
            }
        }
        Ok(())
    }

    fn stall(
        &mut self,
        tick: i64,
        priority_rank: usize,
        reason: LiquidationStallReasonV1,
    ) -> Result<LiquidationBatchDecisionV1, LiquidationPlanError> {
        let (instrument_id, lot_id) = self
            .entries
            .get(priority_rank)
            .map(|entry| {
                (
                    entry.candidate.instrument_id.clone(),
                    entry.candidate.lot_id.clone(),
                )
            })
            .ok_or_else(|| {
                LiquidationPlanError::new(
                    LiquidationPlanErrorCode::ContractMismatch,
                    "plan.priorityEntry.stall",
                )
            })?;
        self.register_stall_tick(tick)?;
        if matches!(
            self.status,
            LiquidationPlanStatusV1::Approved | LiquidationPlanStatusV1::Executing
        ) {
            self.status = LiquidationPlanStatusV1::Executing;
        }
        Ok(LiquidationBatchDecisionV1::LiquidityStall(
            LiquidationStallV1 {
                tick,
                instrument_id,
                lot_id,
                reason,
                consecutive_stalls: self.consecutive_stalls,
                manual_review_required: self.manual_review_required(),
            },
        ))
    }

    fn register_stall_tick(&mut self, tick: i64) -> Result<(), LiquidationPlanError> {
        let next = self.preview_stall_count(tick)?;
        self.commit_stall_tick(tick, next);
        Ok(())
    }

    fn preview_stall_count(&self, tick: i64) -> Result<u32, LiquidationPlanError> {
        if self.last_stall_tick == Some(tick) || self.last_fill_tick == Some(tick) {
            Ok(self.consecutive_stalls)
        } else {
            self.consecutive_stalls
                .checked_add(1)
                .ok_or_else(|| LiquidationPlanError::overflow("plan.consecutiveStalls"))
        }
    }

    fn commit_stall_tick(&mut self, tick: i64, next: u32) {
        if next != self.consecutive_stalls {
            self.consecutive_stalls = next;
            self.last_stall_tick = Some(tick);
        }
    }
}

fn risk_score_ppm(
    numerator_minor_units: i64,
    denominator_minor_units: i64,
) -> Result<i64, LiquidationPlanError> {
    if numerator_minor_units < 0 || denominator_minor_units <= 0 {
        return Err(LiquidationPlanError::new(
            LiquidationPlanErrorCode::InvalidQuantity,
            "riskScore",
        ));
    }
    let numerator = i128::from(numerator_minor_units)
        .checked_mul(i128::from(RATE_PPM_UNIT_DENOMINATOR))
        .ok_or_else(|| LiquidationPlanError::overflow("riskScore.numerator"))?;
    i64::try_from(numerator.div_euclid(i128::from(denominator_minor_units)))
        .map_err(|_| LiquidationPlanError::overflow("riskScore"))
}

fn money_add(left: Money, right: Money) -> Result<Money, LiquidationPlanError> {
    left.checked_add(right)
        .map_err(|_| LiquidationPlanError::overflow("money.add"))
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, LiquidationPlanError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(LiquidationPlanError::new(
            LiquidationPlanErrorCode::InvalidIdentifier,
            field,
        ));
    }
    Ok(value)
}

fn map_stock_instrument_id(
    legacy: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> Result<String, LiquidationPlanError> {
    if !legacy.starts_with("equity:") && !legacy.starts_with("eq.") {
        return Ok(legacy.to_owned());
    }
    instrument_ids.get(legacy).cloned().ok_or_else(|| {
        LiquidationPlanError::new(LiquidationPlanErrorCode::InvalidIdentifier, "instrumentId")
    })
}

fn require_sha256(value: String, field: &'static str) -> Result<String, LiquidationPlanError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(LiquidationPlanError::new(
            LiquidationPlanErrorCode::InvalidEvidence,
            field,
        ));
    }
    Ok(value)
}

fn require_budget_sha256(
    value: String,
    field: &'static str,
) -> Result<String, LiquidationPlanError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(LiquidationPlanError::new(
            LiquidationPlanErrorCode::InvalidBudget,
            field,
        ));
    }
    Ok(value)
}

fn require_non_negative(amount: Money, field: &'static str) -> Result<(), LiquidationPlanError> {
    if amount.minor_units() < 0 {
        return Err(LiquidationPlanError::new(
            LiquidationPlanErrorCode::InvalidQuantity,
            field,
        ));
    }
    Ok(())
}
