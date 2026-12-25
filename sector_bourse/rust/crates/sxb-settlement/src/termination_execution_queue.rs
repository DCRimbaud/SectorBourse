//! 单账户终止执行队列的累计数量、状态和父引用证据。
//!
//! 队列绑定终止事件、账户、标的、执行计划、价格记录和原始持仓数量；QUEUED、
//! PARTIALLY_SETTLED、SETTLED、DEFERRED 与 FENCED 必须与累计批次数量和父对象状态一致。
//! 证据失效时队列冻结，不得继续变更。
//!
//! 本模块只保存不可变队列值，不执行批次、不修改持仓或账本，也不写 StateStore。批次与现金流
//! 的引用计数和排序由 termination-store 快照统一校验。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_types::Quantity;

use super::{
    SettlementError, TerminationExecutionPlanRefV1, TerminationExecutionPlanStatusV1,
    TerminationPriceRecordV1, TerminationPriceStatusV1,
};

/// 稳定执行状态用于一个账户终止队列。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationQueueStatusV1 {
    /// 无已提交 cash-settlement 批次存在。
    Queued,
    /// 在至少一个批次已提交当 剩余数量是 正。
    PartiallySettled,
    /// 每个结算前数量单位都已结算。
    Settled,
    /// 队列正在等待预算、价格样本或人工修复。
    Deferred,
    /// 证据已不再闭合，队列必须停止变更。
    Fenced,
}

impl TerminationQueueStatusV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Queued => "QUEUED",
            Self::PartiallySettled => "PARTIALLY_SETTLED",
            Self::Settled => "SETTLED",
            Self::Deferred => "DEFERRED",
            Self::Fenced => "FENCED",
        }
    }
}

/// 不可变账户执行队列用于一个已签发终止计划。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationExecutionQueueV1 {
    queue_id: String,
    plan: TerminationExecutionPlanRefV1,
    account_id: String,
    price_record_id: String,
    record_series_id: String,
    record_version: u32,
    record_hash: String,
    game_day: u64,
    collection_end_game_day: u64,
    sample_window_hash: String,
    record_state_generation: u64,
    last_quote_state_generation: u64,
    last_committed_state_generation: u64,
    pre_settlement_remaining: Quantity,
    settled_quantity: Quantity,
    remaining_quantity: Quantity,
    next_batch_sequence: u32,
    last_committed_batch_sequence: u32,
    last_quote_id: Option<String>,
    status: TerminationQueueStatusV1,
    queue_hash: String,
}

impl TerminationExecutionQueueV1 {
    /// 创建一个完整地关闭终止执行队列。
    ///
    /// # 错误
    ///
    /// 出错时返回错误当计划/记录身份, 数量 conservation, 序列, 或状态
    /// 校验失败。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        queue_id: String,
        plan: TerminationExecutionPlanRefV1,
        account_id: String,
        record: &TerminationPriceRecordV1,
        last_quote_state_generation: u64,
        last_committed_state_generation: u64,
        pre_settlement_remaining: Quantity,
        settled_quantity: Quantity,
        remaining_quantity: Quantity,
        next_batch_sequence: u32,
        last_committed_batch_sequence: u32,
        last_quote_id: Option<String>,
        status: TerminationQueueStatusV1,
    ) -> Result<Self, SettlementError> {
        if plan.status() != TerminationExecutionPlanStatusV1::Issued
            || record.status() != TerminationPriceStatusV1::Certified
            || plan.termination_price_record_id() != record.record_id()
            || plan.record_hash() != record.record_hash()
            || plan.termination_event_id() != record.termination_event_id()
            || plan.instrument_id() != record.instrument_id()
            || plan.termination_kind() != record.termination_kind()
            || plan.game_day() != record.game_day()
        {
            return Err(SettlementError::new(
                "queue plan and price record do not close",
            ));
        }
        if last_quote_state_generation > i64::MAX as u64
            || last_committed_state_generation > i64::MAX as u64
        {
            return Err(SettlementError::new(
                "queue generations exceed Java long range",
            ));
        }
        if pre_settlement_remaining.units() <= 0
            || settled_quantity
                .units()
                .checked_add(remaining_quantity.units())
                != Some(pre_settlement_remaining.units())
        {
            return Err(SettlementError::new(
                "queue settled and remaining quantities do not conserve",
            ));
        }
        if next_batch_sequence == 0
            || last_committed_batch_sequence
                .checked_add(1)
                .is_none_or(|expected| next_batch_sequence != expected)
        {
            return Err(SettlementError::new("queue batch sequences do not close"));
        }
        let last_quote_id = last_quote_id
            .map(|value| require_identifier(value, "last_quote_id", 160))
            .transpose()?;
        validate_status(remaining_quantity, settled_quantity, status)?;
        let mut queue = Self {
            queue_id: require_identifier(queue_id, "queue_id", 160)?,
            plan,
            account_id: require_identifier(account_id, "account_id", 64)?,
            price_record_id: record.record_id().to_owned(),
            record_series_id: record.record_series_id().to_owned(),
            record_version: record.record_version(),
            record_hash: record.record_hash().to_owned(),
            game_day: record.game_day(),
            collection_end_game_day: record.collection_end_game_day(),
            sample_window_hash: record.sample_window_hash().to_owned(),
            record_state_generation: record.state_generation(),
            last_quote_state_generation,
            last_committed_state_generation,
            pre_settlement_remaining,
            settled_quantity,
            remaining_quantity,
            next_batch_sequence,
            last_committed_batch_sequence,
            last_quote_id,
            status,
            queue_hash: String::new(),
        };
        queue.queue_hash = queue.compute_hash()?;
        Ok(queue)
    }

    /// 重新计算规范队列哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    /// 返回队列身份。
    #[must_use]
    pub fn queue_id(&self) -> &str {
        &self.queue_id
    }

    /// 返回精确已签发计划引用。
    #[must_use]
    pub const fn plan(&self) -> &TerminationExecutionPlanRefV1 {
        &self.plan
    }

    /// 返回所属账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回 price-record 身份。
    #[must_use]
    pub fn price_record_id(&self) -> &str {
        &self.price_record_id
    }

    /// 返回 record-series 身份。
    #[must_use]
    pub fn record_series_id(&self) -> &str {
        &self.record_series_id
    }

    /// 返回记录版本。
    #[must_use]
    pub const fn record_version(&self) -> u32 {
        self.record_version
    }

    /// 返回记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 返回定价截止日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回最终 collection 日。
    #[must_use]
    pub const fn collection_end_game_day(&self) -> u64 {
        self.collection_end_game_day
    }

    /// 返回 sample-window 哈希。
    #[must_use]
    pub fn sample_window_hash(&self) -> &str {
        &self.sample_window_hash
    }

    /// 返回 historical 记录代。
    #[must_use]
    pub const fn record_state_generation(&self) -> u64 {
        self.record_state_generation
    }

    /// 返回最新报价代。
    #[must_use]
    pub const fn last_quote_state_generation(&self) -> u64 {
        self.last_quote_state_generation
    }

    /// 返回最新已提交代。
    #[must_use]
    pub const fn last_committed_state_generation(&self) -> u64 {
        self.last_committed_state_generation
    }

    /// 返回原始结算前数量。
    #[must_use]
    pub const fn pre_settlement_remaining(&self) -> Quantity {
        self.pre_settlement_remaining
    }

    /// 返回已结算数量。
    #[must_use]
    pub const fn settled_quantity(&self) -> Quantity {
        self.settled_quantity
    }

    /// 返回剩余数量。
    #[must_use]
    pub const fn remaining_quantity(&self) -> Quantity {
        self.remaining_quantity
    }

    /// 返回下一个批次序列。
    #[must_use]
    pub const fn next_batch_sequence(&self) -> u32 {
        self.next_batch_sequence
    }

    /// 返回最新已提交批次序列。
    #[must_use]
    pub const fn last_committed_batch_sequence(&self) -> u32 {
        self.last_committed_batch_sequence
    }

    /// 返回可选最新报价身份。
    #[must_use]
    pub fn last_quote_id(&self) -> Option<&str> {
        self.last_quote_id.as_deref()
    }

    /// 返回队列状态。
    #[must_use]
    pub const fn status(&self) -> TerminationQueueStatusV1 {
        self.status
    }

    /// 返回规范队列哈希。
    #[must_use]
    pub fn queue_hash(&self) -> &str {
        &self.queue_hash
    }

    /// 从已持久化字段重新计算队列哈希，并在计算前校验标识和数量标签。
    #[allow(clippy::too_many_arguments)]
    pub fn recompute_hash_from_fields(
        queue_id: String,
        plan_id: String,
        plan_hash: String,
        account_id: String,
        price_record_id: String,
        record_series_id: String,
        record_version: u32,
        record_hash: String,
        game_day: u64,
        collection_end_game_day: u64,
        sample_window_hash: String,
        record_state_generation: u64,
        last_quote_state_generation: u64,
        last_committed_state_generation: u64,
        pre_settlement_remaining_units: i64,
        settled_quantity_units: i64,
        remaining_quantity_units: i64,
        next_batch_sequence: u32,
        last_committed_batch_sequence: u32,
        last_quote_id: Option<String>,
        status: TerminationQueueStatusV1,
    ) -> Result<String, SettlementError> {
        if record_version == 0 {
            return Err(SettlementError::new(
                "queue record version must be positive",
            ));
        }
        let queue_id = require_identifier(queue_id, "queue_id", 160)?;
        let plan_id = require_identifier(plan_id, "plan_id", 160)?;
        let plan_hash = require_hash(plan_hash, "plan_hash")?;
        let account_id = require_identifier(account_id, "account_id", 64)?;
        let price_record_id = require_identifier(price_record_id, "price_record_id", 160)?;
        let record_series_id = require_identifier(record_series_id, "record_series_id", 160)?;
        let record_hash = require_hash(record_hash, "record_hash")?;
        let sample_window_hash = require_hash(sample_window_hash, "sample_window_hash")?;
        let last_quote_id = last_quote_id
            .map(|value| require_identifier(value, "last_quote_id", 160))
            .transpose()?;
        let pre_settlement_remaining = Quantity::from_units(pre_settlement_remaining_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        let settled_quantity = Quantity::from_units(settled_quantity_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        let remaining_quantity = Quantity::from_units(remaining_quantity_units)
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        if pre_settlement_remaining.units() <= 0
            || settled_quantity
                .units()
                .checked_add(remaining_quantity.units())
                != Some(pre_settlement_remaining.units())
            || next_batch_sequence == 0
            || last_committed_batch_sequence
                .checked_add(1)
                .is_none_or(|expected| next_batch_sequence != expected)
        {
            return Err(SettlementError::new(
                "queue quantities or sequences do not close",
            ));
        }
        validate_status(remaining_quantity, settled_quantity, status)?;
        queue_hash_from_parts(
            &queue_id,
            &plan_id,
            &plan_hash,
            &account_id,
            &price_record_id,
            &record_series_id,
            record_version,
            &record_hash,
            game_day,
            collection_end_game_day,
            &sample_window_hash,
            record_state_generation,
            last_quote_state_generation,
            last_committed_state_generation,
            pre_settlement_remaining.units(),
            settled_quantity.units(),
            remaining_quantity.units(),
            next_batch_sequence,
            last_committed_batch_sequence,
            last_quote_id.as_deref(),
            status,
        )
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        queue_hash_from_parts(
            &self.queue_id,
            self.plan.plan_id(),
            self.plan.plan_hash(),
            &self.account_id,
            &self.price_record_id,
            &self.record_series_id,
            self.record_version,
            &self.record_hash,
            self.game_day,
            self.collection_end_game_day,
            &self.sample_window_hash,
            self.record_state_generation,
            self.last_quote_state_generation,
            self.last_committed_state_generation,
            self.pre_settlement_remaining.units(),
            self.settled_quantity.units(),
            self.remaining_quantity.units(),
            self.next_batch_sequence,
            self.last_committed_batch_sequence,
            self.last_quote_id.as_deref(),
            self.status,
        )
    }
}

#[allow(clippy::too_many_arguments)]
fn queue_hash_from_parts(
    queue_id: &str,
    plan_id: &str,
    plan_hash: &str,
    account_id: &str,
    price_record_id: &str,
    record_series_id: &str,
    record_version: u32,
    record_hash: &str,
    game_day: u64,
    collection_end_game_day: u64,
    sample_window_hash: &str,
    record_state_generation: u64,
    last_quote_state_generation: u64,
    last_committed_state_generation: u64,
    pre_settlement_remaining_units: i64,
    settled_quantity_units: i64,
    remaining_quantity_units: i64,
    next_batch_sequence: u32,
    last_committed_batch_sequence: u32,
    last_quote_id: Option<&str>,
    status: TerminationQueueStatusV1,
) -> Result<String, SettlementError> {
    let mut writer = writer("TERMINATION_EXECUTION_QUEUE_V1")?;
    text(&mut writer, queue_id)?;
    text(&mut writer, plan_id)?;
    text(&mut writer, plan_hash)?;
    text(&mut writer, account_id)?;
    text(&mut writer, price_record_id)?;
    text(&mut writer, record_series_id)?;
    text(&mut writer, &record_version.to_string())?;
    text(&mut writer, record_hash)?;
    text(&mut writer, &game_day.to_string())?;
    text(&mut writer, &collection_end_game_day.to_string())?;
    text(&mut writer, sample_window_hash)?;
    text(&mut writer, &record_state_generation.to_string())?;
    text(&mut writer, &last_quote_state_generation.to_string())?;
    text(&mut writer, &last_committed_state_generation.to_string())?;
    text(&mut writer, &pre_settlement_remaining_units.to_string())?;
    text(&mut writer, &settled_quantity_units.to_string())?;
    text(&mut writer, &remaining_quantity_units.to_string())?;
    text(&mut writer, &next_batch_sequence.to_string())?;
    text(&mut writer, &last_committed_batch_sequence.to_string())?;
    text(&mut writer, last_quote_id.unwrap_or("none"))?;
    text(&mut writer, status.persisted_name())?;
    Ok(writer.finish_hex())
}

fn validate_status(
    remaining: Quantity,
    settled: Quantity,
    status: TerminationQueueStatusV1,
) -> Result<(), SettlementError> {
    let valid = if remaining.units() == 0 {
        status == TerminationQueueStatusV1::Settled
    } else if settled.units() > 0 {
        status == TerminationQueueStatusV1::PartiallySettled
    } else {
        matches!(
            status,
            TerminationQueueStatusV1::Queued
                | TerminationQueueStatusV1::Deferred
                | TerminationQueueStatusV1::Fenced
        )
    };
    if valid {
        Ok(())
    } else {
        Err(SettlementError::new(
            "queue status does not match committed quantity progress",
        ))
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
