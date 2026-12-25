//! 现金退市执行计划、费用策略、范围、状态和哈希绑定。
//!
//! 计划引用认证价格记录和终止事件，声明标的范围、费用、折价和结算模式；构造与解码必须复核
//! 父对象状态、身份、上下游哈希及取消/失效条件。计划有效不代表已执行或已有可成交报价。
//!
//! 本模块只保存不可变计划值，不选择账户、不生成批次、不提交账本，也不访问 StateStore 或游戏。
//! 状态变化必须通过显式构造和共享 fixture 保持冻结契约语义。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_types::{Money, RateBps, RatePpm};

use super::{
    SettlementError, TerminationKindV1, TerminationPriceRecordV1, TerminationPriceStatusV1,
};

/// 稳定 scope 种类用于一个终止执行计划。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationPlanScopeKindV1 {
    /// 计划应用到 一个标的。
    Instrument,
}

impl TerminationPlanScopeKindV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Instrument => "INSTRUMENT",
        }
    }
}

/// 稳定终止结算模式。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationSettlementModeV1 {
    /// 剩余多头持仓 settle 在已认证引用价格仅。
    CashOnly,
}

impl TerminationSettlementModeV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::CashOnly => "CASH_ONLY",
        }
    }
}

/// 稳定仅追加终止 execution-plan 状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationExecutionPlanStatusV1 {
    /// 计划可能为已消耗由 post-stop cash-settlement 批次。
    Issued,
    /// 计划在审计前被取消，且没有已提交批次。
    CancelledByAudit,
}

/// 不可变 versioned cash-settlement 费用策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationFeePolicyV1 {
    fee_policy_id: String,
    fee_policy_version: u32,
    settlement_fee_rate: RatePpm,
    fixed_fee: Money,
    explicit_termination_haircut: RateBps,
    fee_policy_hash: String,
}

impl TerminationFeePolicyV1 {
    /// 创建一个已校验费用策略。
    ///
    /// # 错误
    ///
    /// 出错时返回错误用于 blank identifiers, 非正 versions, 或负 economics。
    pub fn new(
        fee_policy_id: String,
        fee_policy_version: u32,
        settlement_fee_rate: RatePpm,
        fixed_fee: Money,
        explicit_termination_haircut: RateBps,
    ) -> Result<Self, SettlementError> {
        if fee_policy_version == 0
            || settlement_fee_rate.ppm() < 0
            || fixed_fee.is_negative()
            || explicit_termination_haircut.minor_units() < 0
        {
            return Err(SettlementError::new(
                "termination fee policy values must be non-negative and versioned",
            ));
        }
        let mut policy = Self {
            fee_policy_id: require_identifier(fee_policy_id, "fee_policy_id", 128)?,
            fee_policy_version,
            settlement_fee_rate,
            fixed_fee,
            explicit_termination_haircut,
            fee_policy_hash: String::new(),
        };
        policy.fee_policy_hash = policy.compute_hash()?;
        Ok(policy)
    }

    /// 返回稳定 fee-policy 身份。
    #[must_use]
    pub fn fee_policy_id(&self) -> &str {
        &self.fee_policy_id
    }

    /// 返回正 fee-policy 版本。
    #[must_use]
    pub const fn fee_policy_version(&self) -> u32 {
        self.fee_policy_version
    }

    /// 返回非负 proportional 费用利率。
    #[must_use]
    pub const fn settlement_fee_rate(&self) -> RatePpm {
        self.settlement_fee_rate
    }

    /// 返回非负固定费用。
    #[must_use]
    pub const fn fixed_fee(&self) -> Money {
        self.fixed_fee
    }

    /// 返回非负 announced haircut。
    #[must_use]
    pub const fn explicit_termination_haircut(&self) -> RateBps {
        self.explicit_termination_haircut
    }

    /// 返回规范费用-策略哈希。
    #[must_use]
    pub fn fee_policy_hash(&self) -> &str {
        &self.fee_policy_hash
    }

    /// 重新计算费用策略的规范哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer("TERMINATION_FEE_POLICY_V1")?;
        text(&mut writer, &self.fee_policy_id)?;
        text(&mut writer, &self.fee_policy_version.to_string())?;
        text(&mut writer, &self.settlement_fee_rate.ppm().to_string())?;
        text(&mut writer, &self.fixed_fee.minor_units().to_string())?;
        text(
            &mut writer,
            &self.explicit_termination_haircut.minor_units().to_string(),
        )?;
        Ok(writer.finish_hex())
    }
}

/// 不可变已签发终止 execution-plan head。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationExecutionPlanV1 {
    plan_schema_version: u32,
    canonical_encoding_version: u32,
    plan_id: String,
    idempotency_key: String,
    plan_policy_version: u32,
    termination_event_id: String,
    termination_price_record_id: String,
    record_series_id: String,
    record_version: u32,
    record_hash: String,
    instrument_id: String,
    scope_kind: TerminationPlanScopeKindV1,
    scope_id: String,
    termination_kind: TerminationKindV1,
    game_day: u64,
    settlement_mode: TerminationSettlementModeV1,
    fee_policy_id: String,
    fee_policy_version: u32,
    fee_policy_hash: String,
    settlement_fee_rate: RatePpm,
    fixed_fee: Money,
    explicit_termination_haircut: RateBps,
    settlement_budget_policy_id: String,
    settlement_queue_policy_version: u32,
    settlement_budget_policy_hash: String,
    issued_tick: u64,
    state_generation: u64,
    status: TerminationExecutionPlanStatusV1,
    plan_hash: String,
}

/// 不可变规范 twelve-字段 termination-plan 引用。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationExecutionPlanRefV1 {
    plan_id: String,
    plan_hash: String,
    termination_event_id: String,
    termination_price_record_id: String,
    record_hash: String,
    instrument_id: String,
    termination_kind: TerminationKindV1,
    game_day: u64,
    state_generation: u64,
    settlement_mode: TerminationSettlementModeV1,
    fee_policy_version: u32,
    status: TerminationExecutionPlanStatusV1,
}

impl TerminationExecutionPlanRefV1 {
    /// 创建一个规范计划引用。
    ///
    /// # 错误
    ///
    /// 出错时返回错误用于无效 identifiers, 哈希, 或零 versions。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        plan_id: String,
        plan_hash: String,
        termination_event_id: String,
        termination_price_record_id: String,
        record_hash: String,
        instrument_id: String,
        termination_kind: TerminationKindV1,
        game_day: u64,
        state_generation: u64,
        settlement_mode: TerminationSettlementModeV1,
        fee_policy_version: u32,
        status: TerminationExecutionPlanStatusV1,
    ) -> Result<Self, SettlementError> {
        if fee_policy_version == 0 {
            return Err(SettlementError::new(
                "plan-reference fee policy version must be positive",
            ));
        }
        Ok(Self {
            plan_id: require_identifier(plan_id, "plan_id", 160)?,
            plan_hash: require_hash(plan_hash, "plan_hash")?,
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
            termination_price_record_id: require_identifier(
                termination_price_record_id,
                "termination_price_record_id",
                160,
            )?,
            record_hash: require_hash(record_hash, "record_hash")?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            termination_kind,
            game_day,
            state_generation,
            settlement_mode,
            fee_policy_version,
            status,
        })
    }

    /// 返回计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// 返回终止事件身份。
    #[must_use]
    pub fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    /// 返回 price-record 身份。
    #[must_use]
    pub fn termination_price_record_id(&self) -> &str {
        &self.termination_price_record_id
    }

    /// 返回价格-记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回终止种类。
    #[must_use]
    pub const fn termination_kind(&self) -> TerminationKindV1 {
        self.termination_kind
    }

    /// 返回定价截止日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回来源代。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    /// 返回结算模式。
    #[must_use]
    pub const fn settlement_mode(&self) -> TerminationSettlementModeV1 {
        self.settlement_mode
    }

    /// 返回 fee-policy 版本。
    #[must_use]
    pub const fn fee_policy_version(&self) -> u32 {
        self.fee_policy_version
    }

    /// 返回计划状态。
    #[must_use]
    pub const fn status(&self) -> TerminationExecutionPlanStatusV1 {
        self.status
    }
}

impl TerminationExecutionPlanV1 {
    /// 创建一个完整地关闭已签发计划从已认证价格且费用 policies。
    ///
    /// # 错误
    ///
    /// 出错时返回错误当 价格记录是 不已认证, 哈希是 无效, 或策略且
    /// 代值是外部契约 ranges。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        plan_id: String,
        idempotency_key: String,
        plan_policy_version: u32,
        record: &TerminationPriceRecordV1,
        fee_policy: &TerminationFeePolicyV1,
        settlement_budget_policy_id: String,
        settlement_queue_policy_version: u32,
        settlement_budget_policy_hash: String,
        issued_tick: u64,
        state_generation: u64,
    ) -> Result<Self, SettlementError> {
        if plan_policy_version == 0
            || settlement_queue_policy_version == 0
            || record.status() != TerminationPriceStatusV1::Certified
            || record.recompute_hash()? != record.record_hash()
        {
            return Err(SettlementError::new(
                "termination plan requires positive policies and a certified price record",
            ));
        }
        let mut plan = Self {
            plan_schema_version: 1,
            canonical_encoding_version: 1,
            plan_id: require_identifier(plan_id, "plan_id", 160)?,
            idempotency_key: require_identifier(idempotency_key, "idempotency_key", 256)?,
            plan_policy_version,
            termination_event_id: record.termination_event_id().to_owned(),
            termination_price_record_id: record.record_id().to_owned(),
            record_series_id: record.record_series_id().to_owned(),
            record_version: record.record_version(),
            record_hash: record.record_hash().to_owned(),
            instrument_id: record.instrument_id().to_owned(),
            scope_kind: TerminationPlanScopeKindV1::Instrument,
            scope_id: record.instrument_id().to_owned(),
            termination_kind: record.termination_kind(),
            game_day: record.game_day(),
            settlement_mode: TerminationSettlementModeV1::CashOnly,
            fee_policy_id: fee_policy.fee_policy_id().to_owned(),
            fee_policy_version: fee_policy.fee_policy_version(),
            fee_policy_hash: fee_policy.fee_policy_hash().to_owned(),
            settlement_fee_rate: fee_policy.settlement_fee_rate(),
            fixed_fee: fee_policy.fixed_fee(),
            explicit_termination_haircut: fee_policy.explicit_termination_haircut(),
            settlement_budget_policy_id: require_identifier(
                settlement_budget_policy_id,
                "settlement_budget_policy_id",
                128,
            )?,
            settlement_queue_policy_version,
            settlement_budget_policy_hash: require_hash(
                settlement_budget_policy_hash,
                "settlement_budget_policy_hash",
            )?,
            issued_tick,
            state_generation,
            status: TerminationExecutionPlanStatusV1::Issued,
            plan_hash: String::new(),
        };
        plan.plan_hash = plan.compute_hash()?;
        Ok(plan)
    }

    /// 重新计算规范计划哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    /// 从已持久化字段重新计算计划哈希；标识、哈希和版本在计算前闭合校验。
    #[allow(clippy::too_many_arguments)]
    pub fn recompute_hash_from_fields(
        plan_schema_version: u32,
        canonical_encoding_version: u32,
        plan_id: String,
        idempotency_key: String,
        plan_policy_version: u32,
        termination_event_id: String,
        termination_price_record_id: String,
        record_series_id: String,
        record_version: u32,
        record_hash: String,
        instrument_id: String,
        scope_kind: TerminationPlanScopeKindV1,
        scope_id: String,
        termination_kind: TerminationKindV1,
        game_day: u64,
        settlement_mode: TerminationSettlementModeV1,
        fee_policy_id: String,
        fee_policy_version: u32,
        fee_policy_hash: String,
        settlement_fee_rate: RatePpm,
        fixed_fee: Money,
        explicit_termination_haircut: RateBps,
        settlement_budget_policy_id: String,
        settlement_queue_policy_version: u32,
        settlement_budget_policy_hash: String,
        issued_tick: u64,
        state_generation: u64,
    ) -> Result<String, SettlementError> {
        if plan_schema_version != 1
            || canonical_encoding_version != 1
            || plan_policy_version == 0
            || record_version == 0
            || fee_policy_version == 0
            || settlement_queue_policy_version == 0
        {
            return Err(SettlementError::new(
                "termination execution plan versions are invalid",
            ));
        }
        let plan = Self {
            plan_schema_version,
            canonical_encoding_version,
            plan_id: require_identifier(plan_id, "plan_id", 160)?,
            idempotency_key: require_identifier(idempotency_key, "idempotency_key", 256)?,
            plan_policy_version,
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
            termination_price_record_id: require_identifier(
                termination_price_record_id,
                "termination_price_record_id",
                160,
            )?,
            record_series_id: require_identifier(record_series_id, "record_series_id", 160)?,
            record_version,
            record_hash: require_hash(record_hash, "record_hash")?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            scope_kind,
            scope_id: require_identifier(scope_id, "scope_id", 128)?,
            termination_kind,
            game_day,
            settlement_mode,
            fee_policy_id: require_identifier(fee_policy_id, "fee_policy_id", 128)?,
            fee_policy_version,
            fee_policy_hash: require_hash(fee_policy_hash, "fee_policy_hash")?,
            settlement_fee_rate,
            fixed_fee,
            explicit_termination_haircut,
            settlement_budget_policy_id: require_identifier(
                settlement_budget_policy_id,
                "settlement_budget_policy_id",
                128,
            )?,
            settlement_queue_policy_version,
            settlement_budget_policy_hash: require_hash(
                settlement_budget_policy_hash,
                "settlement_budget_policy_hash",
            )?,
            issued_tick,
            state_generation,
            status: TerminationExecutionPlanStatusV1::Issued,
            plan_hash: String::new(),
        };
        plan.compute_hash()
    }

    /// 返回计划 schema 版本。
    #[must_use]
    pub const fn plan_schema_version(&self) -> u32 {
        self.plan_schema_version
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回稳定计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回稳定幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回正 plan-policy 版本。
    #[must_use]
    pub const fn plan_policy_version(&self) -> u32 {
        self.plan_policy_version
    }

    /// 返回绑定终止事件身份。
    #[must_use]
    pub fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    /// 返回绑定 price-record 身份。
    #[must_use]
    pub fn termination_price_record_id(&self) -> &str {
        &self.termination_price_record_id
    }

    /// 返回绑定 record-series 身份。
    #[must_use]
    pub fn record_series_id(&self) -> &str {
        &self.record_series_id
    }

    /// 返回绑定 price-record 版本。
    #[must_use]
    pub const fn record_version(&self) -> u32 {
        self.record_version
    }

    /// 返回绑定价格-记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 返回绑定标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回计划 scope 种类。
    #[must_use]
    pub const fn scope_kind(&self) -> TerminationPlanScopeKindV1 {
        self.scope_kind
    }

    /// 返回计划 scope 身份。
    #[must_use]
    pub fn scope_id(&self) -> &str {
        &self.scope_id
    }

    /// 返回终止种类。
    #[must_use]
    pub const fn termination_kind(&self) -> TerminationKindV1 {
        self.termination_kind
    }

    /// 返回已认证定价截止日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回结算模式。
    #[must_use]
    pub const fn settlement_mode(&self) -> TerminationSettlementModeV1 {
        self.settlement_mode
    }

    /// 返回 fee-policy 身份。
    #[must_use]
    pub fn fee_policy_id(&self) -> &str {
        &self.fee_policy_id
    }

    /// 返回 fee-policy 版本。
    #[must_use]
    pub const fn fee_policy_version(&self) -> u32 {
        self.fee_policy_version
    }

    /// 返回费用-策略哈希。
    #[must_use]
    pub fn fee_policy_hash(&self) -> &str {
        &self.fee_policy_hash
    }

    /// 返回 proportional 费用利率。
    #[must_use]
    pub const fn settlement_fee_rate(&self) -> RatePpm {
        self.settlement_fee_rate
    }

    /// 返回固定费用。
    #[must_use]
    pub const fn fixed_fee(&self) -> Money {
        self.fixed_fee
    }

    /// 返回显式终止 haircut。
    #[must_use]
    pub const fn explicit_termination_haircut(&self) -> RateBps {
        self.explicit_termination_haircut
    }

    /// 返回 settlement-budget 策略身份。
    #[must_use]
    pub fn settlement_budget_policy_id(&self) -> &str {
        &self.settlement_budget_policy_id
    }

    /// 返回正 settlement-queue 策略版本。
    #[must_use]
    pub const fn settlement_queue_policy_version(&self) -> u32 {
        self.settlement_queue_policy_version
    }

    /// 返回 settlement-budget 策略哈希。
    #[must_use]
    pub fn settlement_budget_policy_hash(&self) -> &str {
        &self.settlement_budget_policy_hash
    }

    /// 返回 issuance tick。
    #[must_use]
    pub const fn issued_tick(&self) -> u64 {
        self.issued_tick
    }

    /// 返回来源代。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    /// 返回计划状态。
    #[must_use]
    pub const fn status(&self) -> TerminationExecutionPlanStatusV1 {
        self.status
    }

    /// 返回规范计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// Projects 精确 twelve-字段引用已消耗由执行 owner。
    ///
    /// # 错误
    ///
    /// 此应仅 fail 如果内部值曾 corrupted 之后 construction。
    pub fn reference(&self) -> Result<TerminationExecutionPlanRefV1, SettlementError> {
        TerminationExecutionPlanRefV1::new(
            self.plan_id.clone(),
            self.plan_hash.clone(),
            self.termination_event_id.clone(),
            self.termination_price_record_id.clone(),
            self.record_hash.clone(),
            self.instrument_id.clone(),
            self.termination_kind,
            self.game_day,
            self.state_generation,
            self.settlement_mode,
            self.fee_policy_version,
            self.status,
        )
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer("sector_bourse.termination-execution-plan/v1")?;
        text(&mut writer, &self.plan_schema_version.to_string())?;
        text(&mut writer, &self.canonical_encoding_version.to_string())?;
        text(&mut writer, &self.plan_id)?;
        text(&mut writer, &self.idempotency_key)?;
        text(&mut writer, &self.plan_policy_version.to_string())?;
        text(&mut writer, &self.termination_event_id)?;
        text(&mut writer, &self.termination_price_record_id)?;
        text(&mut writer, &self.record_series_id)?;
        text(&mut writer, &self.record_version.to_string())?;
        text(&mut writer, &self.record_hash)?;
        text(&mut writer, &self.instrument_id)?;
        text(&mut writer, self.scope_kind.persisted_name())?;
        text(&mut writer, &self.scope_id)?;
        text(&mut writer, self.termination_kind.persisted_name())?;
        text(&mut writer, &self.game_day.to_string())?;
        text(&mut writer, self.settlement_mode.persisted_name())?;
        text(&mut writer, &self.fee_policy_id)?;
        text(&mut writer, &self.fee_policy_version.to_string())?;
        text(&mut writer, &self.fee_policy_hash)?;
        text(&mut writer, &self.settlement_fee_rate.ppm().to_string())?;
        text(&mut writer, &self.fixed_fee.minor_units().to_string())?;
        text(
            &mut writer,
            &self.explicit_termination_haircut.minor_units().to_string(),
        )?;
        text(&mut writer, &self.settlement_budget_policy_id)?;
        text(
            &mut writer,
            &self.settlement_queue_policy_version.to_string(),
        )?;
        text(&mut writer, &self.settlement_budget_policy_hash)?;
        text(&mut writer, &self.issued_tick.to_string())?;
        text(&mut writer, &self.state_generation.to_string())?;
        Ok(writer.finish_hex())
    }
}

fn writer(domain: &str) -> Result<CanonicalWriter, SettlementError> {
    CanonicalWriter::new(domain).map_err(|failure| SettlementError::new(failure.to_string()))
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), SettlementError> {
    writer
        .text(value)
        .map_err(|failure| SettlementError::new(failure.to_string()))
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, SettlementError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must be visible ASCII without spaces and within length limits"
        )));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, SettlementError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain 64 lower-case hexadecimal digits"
        )));
    }
    Ok(value)
}
