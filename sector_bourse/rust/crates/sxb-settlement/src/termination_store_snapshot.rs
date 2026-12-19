//! 完整 NPC termination store 的不可变快照和规范状态哈希。
//!
//! 构造按稳定身份排序价格记录、计划、命令/结果、队列、批次、现金流和报价，并检查重复身份。
//! 父引用、命令与结果载荷、队列进度、批次/现金流闭包及子对象哈希必须全部闭合后，快照才能
//! 形成；根哈希遵循冻结类别和字段顺序。
//!
//! 本模块只负责聚合值与校验，规范 JSON 在同目录 codec 中。物理 StateStore 发布不在本 crate，
//! 快照成功只证明内部图完整，不证明已持久化或已提交结算。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::CanonicalWriter;

use super::{
    validate_termination_batch_cashflow_closure, SettlementError, TerminationExecutionBatchV1,
    TerminationExecutionPlanV1, TerminationExecutionQueueV1, TerminationLiquidityQuoteV1,
    TerminationPriceRecordV1, TerminationSettlementCashflowV1, TerminationSettlementCommandV1,
    TerminationSettlementResultV1,
};

const SNAPSHOT_HASH_DOMAIN: &str = "TERMINATION_STORE_SNAPSHOT_V1";

/// 一个已提交的结算命令与结果配对。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationStoreSettlementEntryV1 {
    command: TerminationSettlementCommandV1,
    result: TerminationSettlementResultV1,
}

impl TerminationStoreSettlementEntryV1 {
    /// 创建一个命令与结果配对。
    #[must_use]
    pub fn new(
        command: TerminationSettlementCommandV1,
        result: TerminationSettlementResultV1,
    ) -> Self {
        Self { command, result }
    }

    /// 返回已提交命令。
    #[must_use]
    pub const fn command(&self) -> &TerminationSettlementCommandV1 {
        &self.command
    }

    /// 返回已提交结果。
    #[must_use]
    pub const fn result(&self) -> &TerminationSettlementResultV1 {
        &self.result
    }
}

/// NPC 终止执行存储持有的完整不可变快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationStoreSnapshotV1 {
    price_records: Vec<TerminationPriceRecordV1>,
    plans: Vec<TerminationExecutionPlanV1>,
    settlement_entries: Vec<TerminationStoreSettlementEntryV1>,
    queues: Vec<TerminationExecutionQueueV1>,
    batches: Vec<TerminationExecutionBatchV1>,
    cashflows: Vec<TerminationSettlementCashflowV1>,
    quotes: Vec<TerminationLiquidityQuoteV1>,
    state_hash: String,
}

impl TerminationStoreSnapshotV1 {
    /// 创建一个已排序、身份唯一且引用完整闭合的 termination-store 快照。
    ///
    /// # 错误
    ///
    /// 任一子对象哈希、重复身份、父引用、命令/结果载荷、队列进度或批次/现金流边不闭合时
    /// 返回错误。
    pub fn new(
        mut price_records: Vec<TerminationPriceRecordV1>,
        mut plans: Vec<TerminationExecutionPlanV1>,
        mut settlement_entries: Vec<TerminationStoreSettlementEntryV1>,
        mut queues: Vec<TerminationExecutionQueueV1>,
        mut batches: Vec<TerminationExecutionBatchV1>,
        mut cashflows: Vec<TerminationSettlementCashflowV1>,
        mut quotes: Vec<TerminationLiquidityQuoteV1>,
    ) -> Result<Self, SettlementError> {
        price_records.sort_by(|left, right| left.record_id().cmp(right.record_id()));
        plans.sort_by(|left, right| left.plan_id().cmp(right.plan_id()));
        settlement_entries.sort_by(|left, right| {
            left.command
                .idempotency_key()
                .cmp(right.command.idempotency_key())
        });
        queues.sort_by(|left, right| queue_order_key(left).cmp(&queue_order_key(right)));
        batches.sort_by(|left, right| {
            queue_order_key_for_batch(left)
                .cmp(&queue_order_key_for_batch(right))
                .then_with(|| left.batch_sequence().cmp(&right.batch_sequence()))
                .then_with(|| left.batch_id().cmp(right.batch_id()))
        });
        cashflows.sort_by(|left, right| {
            queue_order_key_for_cashflow(left)
                .cmp(&queue_order_key_for_cashflow(right))
                .then_with(|| left.batch_sequence().cmp(&right.batch_sequence()))
                .then_with(|| left.cashflow_id().cmp(right.cashflow_id()))
        });
        quotes.sort_by(|left, right| left.quote_id().cmp(right.quote_id()));

        validate_snapshot_graph(
            &price_records,
            &plans,
            &settlement_entries,
            &queues,
            &batches,
            &cashflows,
            &quotes,
        )?;

        let mut snapshot = Self {
            price_records,
            plans,
            settlement_entries,
            queues,
            batches,
            cashflows,
            quotes,
            state_hash: String::new(),
        };
        snapshot.state_hash = snapshot.compute_state_hash()?;
        Ok(snapshot)
    }

    /// 从一组独立子对象向量创建完整快照。
    ///
    /// # 错误
    ///
    /// 在与 [`Self::new`] 相同的条件下返回错误。
    pub fn from_parts(
        price_records: Vec<TerminationPriceRecordV1>,
        plans: Vec<TerminationExecutionPlanV1>,
        settlement_entries: Vec<TerminationStoreSettlementEntryV1>,
        queues: Vec<TerminationExecutionQueueV1>,
        batches: Vec<TerminationExecutionBatchV1>,
        cashflows: Vec<TerminationSettlementCashflowV1>,
        quotes: Vec<TerminationLiquidityQuoteV1>,
    ) -> Result<Self, SettlementError> {
        Self::new(
            price_records,
            plans,
            settlement_entries,
            queues,
            batches,
            cashflows,
            quotes,
        )
    }

    /// 创建一个空的完整 store 快照。
    pub fn empty() -> Result<Self, SettlementError> {
        Self::new(
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
        )
    }

    /// 按规范记录身份顺序返回仅追加价格记录。
    #[must_use]
    pub fn price_records(&self) -> &[TerminationPriceRecordV1] {
        &self.price_records
    }

    /// 按规范计划身份顺序返回已签发执行计划。
    #[must_use]
    pub fn plans(&self) -> &[TerminationExecutionPlanV1] {
        &self.plans
    }

    /// 按幂等键顺序返回结算命令与结果配对。
    #[must_use]
    pub fn settlement_entries(&self) -> &[TerminationStoreSettlementEntryV1] {
        &self.settlement_entries
    }

    /// 按冻结队列键顺序返回执行队列。
    #[must_use]
    pub fn queues(&self) -> &[TerminationExecutionQueueV1] {
        &self.queues
    }

    /// 先按队列键、再按批次 sequence 顺序返回已提交执行批次。
    #[must_use]
    pub fn batches(&self) -> &[TerminationExecutionBatchV1] {
        &self.batches
    }

    /// 先按队列键、再按批次 sequence 顺序返回已提交现金流。
    #[must_use]
    pub fn cashflows(&self) -> &[TerminationSettlementCashflowV1] {
        &self.cashflows
    }

    /// 按规范报价身份顺序返回已提交流动性报价。
    #[must_use]
    pub fn quotes(&self) -> &[TerminationLiquidityQuoteV1] {
        &self.quotes
    }

    /// 返回规范完整快照哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    fn compute_state_hash(&self) -> Result<String, SettlementError> {
        let mut values = Vec::new();
        for value in &self.price_records {
            values.push(format!("record:{}", value.record_hash()));
        }
        for value in &self.plans {
            values.push(format!("plan:{}", value.plan_hash()));
        }
        for value in &self.queues {
            values.push(format!("queue:{}", value.queue_hash()));
        }
        for value in &self.batches {
            values.push(format!("batch:{}", value.batch_hash()));
        }
        for value in &self.cashflows {
            values.push(format!("cashflow:{}", value.cashflow_payload_hash()));
        }
        for value in &self.settlement_entries {
            values.push(format!("command:{}", value.command.command_hash()));
            values.push(format!("settlement:{}", value.result.recompute_hash()?));
        }
        for value in &self.quotes {
            values.push(format!("quote:{}", value.quote_hash()));
        }

        let mut writer = CanonicalWriter::new(SNAPSHOT_HASH_DOMAIN)
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        writer
            .text(&values.len().to_string())
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        for value in values {
            writer
                .text(&value)
                .map_err(|failure| SettlementError::new(failure.to_string()))?;
        }
        Ok(writer.finish_hex())
    }
}

fn validate_snapshot_graph(
    price_records: &[TerminationPriceRecordV1],
    plans: &[TerminationExecutionPlanV1],
    settlement_entries: &[TerminationStoreSettlementEntryV1],
    queues: &[TerminationExecutionQueueV1],
    batches: &[TerminationExecutionBatchV1],
    cashflows: &[TerminationSettlementCashflowV1],
    quotes: &[TerminationLiquidityQuoteV1],
) -> Result<(), SettlementError> {
    let record_by_id = index_records(price_records)?;
    validate_record_series(price_records)?;
    let plan_by_id = index_plans(plans)?;
    validate_plans(plans, &record_by_id)?;
    let quote_by_id = index_quotes(quotes)?;
    validate_quotes(quotes, &plan_by_id, &record_by_id)?;
    let queue_by_id = index_queues(queues)?;
    validate_queues(queues, &plan_by_id, &record_by_id)?;
    let batch_by_id = index_batches(batches)?;
    validate_batches(batches, &plan_by_id, &quote_by_id)?;
    let cashflow_by_id = index_cashflows(cashflows)?;
    validate_cashflows(cashflows, &plan_by_id, &record_by_id, &quote_by_id)?;
    let entry_counts = validate_settlement_entries(
        settlement_entries,
        &plan_by_id,
        &quote_by_id,
        &queue_by_id,
        &batch_by_id,
        &cashflow_by_id,
    )?;
    validate_complete_edges(
        batches,
        cashflows,
        queues,
        &quote_by_id,
        &cashflow_by_id,
        &entry_counts,
    )
}

fn queue_order_key(value: &TerminationExecutionQueueV1) -> (usize, &str, &str) {
    queue_order_key_parts(value.plan().plan_id(), value.account_id())
}

fn queue_order_key_for_batch(value: &TerminationExecutionBatchV1) -> (usize, &str, &str) {
    queue_order_key_parts(value.plan().plan_id(), value.account_id())
}

fn queue_order_key_for_cashflow(value: &TerminationSettlementCashflowV1) -> (usize, &str, &str) {
    queue_order_key_parts(value.plan_id(), value.account_id())
}

fn queue_order_key_parts<'a>(plan_id: &'a str, account_id: &'a str) -> (usize, &'a str, &'a str) {
    (plan_id.len(), plan_id, account_id)
}

fn index_records(
    values: &[TerminationPriceRecordV1],
) -> Result<BTreeMap<&str, &TerminationPriceRecordV1>, SettlementError> {
    let mut result = BTreeMap::new();
    let mut idempotency_keys = BTreeSet::new();
    let mut series_versions = BTreeSet::new();
    for value in values {
        if result.insert(value.record_id(), value).is_some()
            || !idempotency_keys.insert(value.idempotency_key())
            || !series_versions.insert((value.record_series_id(), value.record_version()))
        {
            return Err(SettlementError::new(
                "duplicate termination price record identity",
            ));
        }
        if value.recompute_hash()? != value.record_hash() {
            return Err(SettlementError::new(
                "termination price record hash mismatch",
            ));
        }
    }
    Ok(result)
}

fn validate_record_series(values: &[TerminationPriceRecordV1]) -> Result<(), SettlementError> {
    let mut by_series: BTreeMap<&str, Vec<&TerminationPriceRecordV1>> = BTreeMap::new();
    for value in values {
        by_series
            .entry(value.record_series_id())
            .or_default()
            .push(value);
    }
    for records in by_series.values_mut() {
        records.sort_by_key(|value| value.record_version());
        for (index, record) in records.iter().enumerate() {
            let expected_version = u32::try_from(index)
                .ok()
                .and_then(|value| value.checked_add(1))
                .ok_or_else(|| SettlementError::new("price-record series is too large"))?;
            if record.record_version() != expected_version {
                return Err(SettlementError::new(
                    "price-record series versions are not consecutive",
                ));
            }
            let expected_supersedes = index
                .checked_sub(1)
                .and_then(|previous| records.get(previous))
                .map(|previous| previous.record_id());
            if record.supersedes_record_id() != expected_supersedes {
                return Err(SettlementError::new(
                    "price-record supersedes chain does not close",
                ));
            }
        }
    }
    Ok(())
}

fn index_plans(
    values: &[TerminationExecutionPlanV1],
) -> Result<BTreeMap<&str, &TerminationExecutionPlanV1>, SettlementError> {
    let mut result = BTreeMap::new();
    let mut idempotency_keys = BTreeSet::new();
    for value in values {
        if result.insert(value.plan_id(), value).is_some()
            || !idempotency_keys.insert(value.idempotency_key())
        {
            return Err(SettlementError::new(
                "duplicate termination execution plan identity",
            ));
        }
    }
    Ok(result)
}

fn validate_plans(
    values: &[TerminationExecutionPlanV1],
    records: &BTreeMap<&str, &TerminationPriceRecordV1>,
) -> Result<(), SettlementError> {
    for value in values {
        let record = required(records, value.termination_price_record_id(), "price record")?;
        if value.recompute_hash()? != value.plan_hash()
            || value.termination_event_id() != record.termination_event_id()
            || value.record_series_id() != record.record_series_id()
            || value.record_version() != record.record_version()
            || value.record_hash() != record.record_hash()
            || value.instrument_id() != record.instrument_id()
            || value.termination_kind() != record.termination_kind()
            || value.game_day() != record.game_day()
        {
            return Err(SettlementError::new(
                "termination plan and price record do not close",
            ));
        }
    }
    Ok(())
}

fn index_quotes(
    values: &[TerminationLiquidityQuoteV1],
) -> Result<BTreeMap<&str, &TerminationLiquidityQuoteV1>, SettlementError> {
    let mut result = BTreeMap::new();
    let mut idempotency_keys = BTreeSet::new();
    let mut logical_identities = BTreeSet::new();
    for value in values {
        let logical = (
            value.plan_id(),
            value.plan_hash(),
            value.account_id(),
            value.settlement_game_day(),
            value.state_generation(),
        );
        if result.insert(value.quote_id(), value).is_some()
            || !idempotency_keys.insert(value.idempotency_key())
            || !logical_identities.insert(logical)
        {
            return Err(SettlementError::new(
                "duplicate termination liquidity quote identity",
            ));
        }
        if value.recompute_hash()? != value.quote_hash() {
            return Err(SettlementError::new(
                "termination liquidity quote hash mismatch",
            ));
        }
    }
    Ok(result)
}

fn validate_quotes(
    values: &[TerminationLiquidityQuoteV1],
    plans: &BTreeMap<&str, &TerminationExecutionPlanV1>,
    records: &BTreeMap<&str, &TerminationPriceRecordV1>,
) -> Result<(), SettlementError> {
    for value in values {
        let plan = required(plans, value.plan_id(), "execution plan")?;
        let record = required(records, value.termination_price_record_id(), "price record")?;
        super::validate_termination_liquidity_quote_references(value, plan, record)?;
    }
    Ok(())
}

fn index_queues(
    values: &[TerminationExecutionQueueV1],
) -> Result<BTreeMap<&str, &TerminationExecutionQueueV1>, SettlementError> {
    let mut result = BTreeMap::new();
    let mut plan_accounts = BTreeSet::new();
    for value in values {
        if result.insert(value.queue_id(), value).is_some()
            || !plan_accounts.insert((value.plan().plan_id(), value.account_id()))
        {
            return Err(SettlementError::new(
                "duplicate termination execution queue identity",
            ));
        }
    }
    Ok(result)
}

fn validate_queues(
    values: &[TerminationExecutionQueueV1],
    plans: &BTreeMap<&str, &TerminationExecutionPlanV1>,
    records: &BTreeMap<&str, &TerminationPriceRecordV1>,
) -> Result<(), SettlementError> {
    for value in values {
        let plan = required(plans, value.plan().plan_id(), "execution plan")?;
        let record = required(records, value.price_record_id(), "price record")?;
        if value.plan() != &plan.reference()?
            || value.recompute_hash()? != value.queue_hash()
            || value.record_series_id() != record.record_series_id()
            || value.record_version() != record.record_version()
            || value.record_hash() != record.record_hash()
            || value.game_day() != record.game_day()
            || value.collection_end_game_day() != record.collection_end_game_day()
            || value.sample_window_hash() != record.sample_window_hash()
            || value.record_state_generation() != record.state_generation()
        {
            return Err(SettlementError::new(
                "termination queue references do not close",
            ));
        }
    }
    Ok(())
}

fn index_batches(
    values: &[TerminationExecutionBatchV1],
) -> Result<BTreeMap<&str, &TerminationExecutionBatchV1>, SettlementError> {
    let mut result = BTreeMap::new();
    let mut idempotency_keys = BTreeSet::new();
    let mut queue_sequences = BTreeSet::new();
    for value in values {
        let queue_sequence = (
            value.plan().plan_id(),
            value.account_id(),
            value.batch_sequence(),
        );
        if result.insert(value.batch_id(), value).is_some()
            || !idempotency_keys.insert(value.idempotency_key())
            || !queue_sequences.insert(queue_sequence)
        {
            return Err(SettlementError::new(
                "duplicate termination execution batch identity",
            ));
        }
    }
    Ok(result)
}

fn validate_batches(
    values: &[TerminationExecutionBatchV1],
    plans: &BTreeMap<&str, &TerminationExecutionPlanV1>,
    quotes: &BTreeMap<&str, &TerminationLiquidityQuoteV1>,
) -> Result<(), SettlementError> {
    for value in values {
        let plan = required(plans, value.plan().plan_id(), "execution plan")?;
        let quote = required(quotes, value.quote_id(), "liquidity quote")?;
        if value.plan() != &plan.reference()?
            || value.recompute_hash_for_validation()? != value.batch_hash()
            || value.quote_hash() != quote.quote_hash()
            || value.account_id() != quote.account_id()
            || value.settlement_game_day() != quote.settlement_game_day()
            || value.state_generation() != quote.state_generation()
            || value.market_evidence_hash() != quote.market_evidence_hash()
            || value.status() != super::TerminationExecutionBatchStatusV1::Committed
        {
            return Err(SettlementError::new(
                "termination batch references do not close",
            ));
        }
    }
    Ok(())
}

fn index_cashflows(
    values: &[TerminationSettlementCashflowV1],
) -> Result<BTreeMap<&str, &TerminationSettlementCashflowV1>, SettlementError> {
    let mut result = BTreeMap::new();
    let mut idempotency_keys = BTreeSet::new();
    let mut queue_sequences = BTreeSet::new();
    for value in values {
        let queue_sequence = (value.plan_id(), value.account_id(), value.batch_sequence());
        if result.insert(value.cashflow_id(), value).is_some()
            || !idempotency_keys.insert(value.idempotency_key())
            || !queue_sequences.insert(queue_sequence)
        {
            return Err(SettlementError::new(
                "duplicate termination settlement cashflow identity",
            ));
        }
    }
    Ok(result)
}

fn validate_cashflows(
    values: &[TerminationSettlementCashflowV1],
    plans: &BTreeMap<&str, &TerminationExecutionPlanV1>,
    records: &BTreeMap<&str, &TerminationPriceRecordV1>,
    quotes: &BTreeMap<&str, &TerminationLiquidityQuoteV1>,
) -> Result<(), SettlementError> {
    for value in values {
        let plan = required(plans, value.plan_id(), "execution plan")?;
        let record = required(records, value.termination_price_record_id(), "price record")?;
        let quote = required(quotes, value.quote_id(), "liquidity quote")?;
        if value.plan_hash() != plan.plan_hash()
            || value.quote_hash() != quote.quote_hash()
            || value.account_id() != quote.account_id()
            || value.settlement_game_day() != quote.settlement_game_day()
            || value.state_generation() != quote.state_generation()
            || value.cashflow_payload_hash() != value.recompute_payload_hash_for_validation()?
            || value.record_series_id() != record.record_series_id()
            || value.record_version() != record.record_version()
            || record.record_hash() != value.record_hash()
        {
            return Err(SettlementError::new(
                "termination cashflow references do not close",
            ));
        }
    }
    Ok(())
}

#[derive(Default)]
struct EntryReferenceCounts<'a> {
    batches: BTreeMap<&'a str, usize>,
    cashflows: BTreeMap<&'a str, usize>,
}

fn validate_settlement_entries<'a>(
    values: &'a [TerminationStoreSettlementEntryV1],
    plans: &BTreeMap<&'a str, &'a TerminationExecutionPlanV1>,
    quotes: &BTreeMap<&'a str, &'a TerminationLiquidityQuoteV1>,
    queues: &BTreeMap<&'a str, &'a TerminationExecutionQueueV1>,
    batches: &BTreeMap<&'a str, &'a TerminationExecutionBatchV1>,
    cashflows: &BTreeMap<&'a str, &'a TerminationSettlementCashflowV1>,
) -> Result<EntryReferenceCounts<'a>, SettlementError> {
    let mut idempotency_keys = BTreeSet::new();
    let mut counts = EntryReferenceCounts::default();
    for value in values {
        let command = value.command();
        let result = value.result();
        if !idempotency_keys.insert(command.idempotency_key())
            || command.recompute_hash()? != command.command_hash()
        {
            return Err(SettlementError::new(
                "duplicate or invalid termination settlement command",
            ));
        }
        required(plans, command.plan_id(), "execution plan")?;
        let quote = required(quotes, command.quote_id(), "liquidity quote")?;
        if command.quote_hash() != quote.quote_hash()
            || command.plan_id() != quote.plan_id()
            || command.account_id() != quote.account_id()
            || command.instrument_id() != quote.instrument_id()
            || command.expected_market_evidence_hash() != quote.market_evidence_hash()
            || command.settlement_game_day() != quote.settlement_game_day()
            || command.state_generation() != quote.state_generation()
        {
            return Err(SettlementError::new(
                "settlement command quote fence does not close",
            ));
        }
        if let (Some(batch_id), Some(cashflow_id), Some(queue_id)) =
            (result.batch_id(), result.cashflow_id(), result.queue_id())
        {
            let batch = required(batches, batch_id, "execution batch")?;
            let cashflow = required(cashflows, cashflow_id, "settlement cashflow")?;
            let queue = required(queues, queue_id, "execution queue")?;
            validate_successful_entry(command, batch, cashflow, queue)?;
            increment(&mut counts.batches, batch_id)?;
            increment(&mut counts.cashflows, cashflow_id)?;
        } else if result.batch_id().is_some()
            || result.cashflow_id().is_some()
            || result.queue_id().is_some()
        {
            return Err(SettlementError::new(
                "settlement result references are incomplete",
            ));
        }
    }
    Ok(counts)
}

fn validate_successful_entry(
    command: &TerminationSettlementCommandV1,
    batch: &TerminationExecutionBatchV1,
    cashflow: &TerminationSettlementCashflowV1,
    queue: &TerminationExecutionQueueV1,
) -> Result<(), SettlementError> {
    if command.account_id() != batch.account_id()
        || command.plan_id() != batch.plan().plan_id()
        || command.quote_id() != batch.quote_id()
        || command.quote_hash() != batch.quote_hash()
        || command.expected_market_evidence_hash() != batch.market_evidence_hash()
        || command.settlement_game_day() != batch.settlement_game_day()
        || command.state_generation() != batch.state_generation()
        || command.account_id() != cashflow.account_id()
        || command.plan_id() != cashflow.plan_id()
        || command.quote_id() != cashflow.quote_id()
        || command.quote_hash() != cashflow.quote_hash()
        || command.settlement_game_day() != cashflow.settlement_game_day()
        || command.state_generation() != cashflow.state_generation()
        || command.account_id() != queue.account_id()
        || command.plan_id() != queue.plan().plan_id()
        || batch.settlement_cashflow_id() != cashflow.cashflow_id()
        || batch.batch_sequence() != cashflow.batch_sequence()
        || batch.cashflow_version() != cashflow.cashflow_version()
        || batch.cashflow_payload_hash() != cashflow.cashflow_payload_hash()
        || batch.termination_batch_identity_hash() != cashflow.termination_batch_identity_hash()
        || batch.ledger_transaction_id() != cashflow.ledger_transaction().transaction_id()
        || batch.batch_quantity() != cashflow.settled_quantity()
        || batch.batch_notional() != cashflow.gross_notional()
        || batch.reference_price() != cashflow.reference_price()
        || queue.last_quote_id() != Some(command.quote_id())
    {
        return Err(SettlementError::new(
            "settlement entry references do not close",
        ));
    }
    validate_termination_batch_cashflow_closure(batch, cashflow)
}

fn validate_complete_edges<'a>(
    batches: &'a [TerminationExecutionBatchV1],
    cashflows: &'a [TerminationSettlementCashflowV1],
    queues: &'a [TerminationExecutionQueueV1],
    quotes: &BTreeMap<&str, &TerminationLiquidityQuoteV1>,
    cashflows_by_id: &BTreeMap<&str, &TerminationSettlementCashflowV1>,
    counts: &EntryReferenceCounts<'_>,
) -> Result<(), SettlementError> {
    for batch in batches {
        let cashflow = required(
            cashflows_by_id,
            batch.settlement_cashflow_id(),
            "settlement cashflow",
        )?;
        if counts.batches.get(batch.batch_id()).copied().unwrap_or(0) != 1
            || counts
                .cashflows
                .get(cashflow.cashflow_id())
                .copied()
                .unwrap_or(0)
                != 1
        {
            return Err(SettlementError::new(
                "batch and cashflow must be referenced by exactly one settlement entry",
            ));
        }
        validate_termination_batch_cashflow_closure(batch, cashflow)?;
    }
    for cashflow in cashflows {
        if counts
            .cashflows
            .get(cashflow.cashflow_id())
            .copied()
            .unwrap_or(0)
            != 1
            || !batches
                .iter()
                .any(|batch| batch.settlement_cashflow_id() == cashflow.cashflow_id())
        {
            return Err(SettlementError::new(
                "settlement cashflow has no closed batch edge",
            ));
        }
    }

    let mut batches_by_queue: BTreeMap<(&str, &str), Vec<&TerminationExecutionBatchV1>> =
        BTreeMap::new();
    for batch in batches {
        batches_by_queue
            .entry((batch.plan().plan_id(), batch.account_id()))
            .or_default()
            .push(batch);
    }
    for queue in queues {
        let values = batches_by_queue
            .get(&(queue.plan().plan_id(), queue.account_id()))
            .map(Vec::as_slice)
            .unwrap_or(&[]);
        let mut sequences = BTreeSet::new();
        let mut quantity = 0_i64;
        for value in values {
            if !sequences.insert(value.batch_sequence()) {
                return Err(SettlementError::new(
                    "queue contains duplicate batch sequences",
                ));
            }
            quantity = quantity
                .checked_add(value.batch_quantity().units())
                .ok_or_else(|| SettlementError::new("queue settled quantity overflow"))?;
        }
        if quantity != queue.settled_quantity().units() {
            return Err(SettlementError::new(
                "queue settled quantity does not equal batch quantities",
            ));
        }
        if values.is_empty() {
            if queue.last_committed_batch_sequence() != 0 || queue.settled_quantity().units() != 0 {
                return Err(SettlementError::new(
                    "empty queue reports committed settlement progress",
                ));
            }
            continue;
        }
        let mut sorted = values.to_vec();
        sorted.sort_by_key(|value| value.batch_sequence());
        let expected_sequences = 1_u32
            ..=u32::try_from(sorted.len())
                .map_err(|_| SettlementError::new("queue batch count exceeds u32"))?;
        if sorted
            .iter()
            .map(|value| value.batch_sequence())
            .ne(expected_sequences)
            || queue.last_committed_batch_sequence() != sorted.len() as u32
        {
            return Err(SettlementError::new(
                "queue batch sequences are not the complete consecutive history",
            ));
        }
        let latest = sorted
            .last()
            .ok_or_else(|| SettlementError::new("non-empty queue has no latest execution batch"))?;
        let quote = required(quotes, latest.quote_id(), "liquidity quote")?;
        if queue.last_committed_state_generation() != latest.state_generation()
            || queue.last_quote_id() != Some(latest.quote_id())
            || queue.last_quote_state_generation() != quote.state_generation()
        {
            return Err(SettlementError::new(
                "queue latest generation or quote fence does not close",
            ));
        }
    }
    Ok(())
}

fn increment<'a>(
    values: &mut BTreeMap<&'a str, usize>,
    key: &'a str,
) -> Result<(), SettlementError> {
    let value = values.entry(key).or_default();
    *value = value
        .checked_add(1)
        .ok_or_else(|| SettlementError::new("settlement reference count overflow"))?;
    Ok(())
}

fn required<'a, T>(
    values: &BTreeMap<&'a str, &'a T>,
    key: &str,
    label: &str,
) -> Result<&'a T, SettlementError> {
    values
        .get(key)
        .copied()
        .ok_or_else(|| SettlementError::new(format!("{label} is unavailable: {key}")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_termination_store_snapshot, encode_termination_store_snapshot,
        TerminationBatchQuoteRefV1, TerminationExecutionBatchStatusV1,
        TerminationLiquidityQuoteStatusV1, TerminationQueueStatusV1,
    };
    use sxb_types::Quantity;

    const SNAPSHOT_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");

    fn fixture() -> Result<TerminationStoreSnapshotV1, Box<dyn std::error::Error>> {
        Ok(decode_termination_store_snapshot(
            SNAPSHOT_JSON.trim_end_matches(['\r', '\n']),
        )?)
    }

    #[test]
    fn constructor_sorts_quotes_and_queues_and_keeps_unreferenced_children(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = fixture()?;
        let base = &snapshot.quotes()[0];
        let extra = TerminationLiquidityQuoteV1::new(
            "00000000000000000000000000000000".to_owned(),
            "extra-quote-key".to_owned(),
            base.plan_id().to_owned(),
            base.plan_hash().to_owned(),
            "account-0".to_owned(),
            base.instrument_id().to_owned(),
            base.termination_event_id().to_owned(),
            base.termination_event_hash().to_owned(),
            base.termination_price_record_id().to_owned(),
            base.record_series_id().to_owned(),
            base.record_version(),
            base.record_hash().to_owned(),
            base.game_day(),
            base.collection_end_game_day(),
            base.sample_window_hash().to_owned(),
            base.record_state_generation(),
            base.settlement_game_day(),
            base.state_generation(),
            base.market_evidence_hash().to_owned(),
            base.notional_budget(),
            base.remaining_daily_notional(),
            base.fee_policy_hash().to_owned(),
            base.fee_policy_version(),
            base.settlement_fee_rate(),
            base.fixed_fee(),
            base.explicit_termination_haircut(),
            base.settlement_mode(),
            base.budget_policy_version(),
            base.budget_policy_hash().to_owned(),
            base.liquidity_policy_version(),
            base.liquidity_policy_hash().to_owned(),
            base.expires_at_tick(),
            TerminationLiquidityQuoteStatusV1::Deferred,
            "NONE".to_owned(),
        )?;
        let plan = &snapshot.plans()[0];
        let record = &snapshot.price_records()[0];
        let queue_y = TerminationExecutionQueueV1::new(
            "aa-queue-y".to_owned(),
            plan.reference()?,
            "account-y".to_owned(),
            record,
            0,
            0,
            Quantity::from_units(1)?,
            Quantity::from_units(0)?,
            Quantity::from_units(1)?,
            1,
            0,
            None,
            TerminationQueueStatusV1::Queued,
        )?;
        let queue_x = TerminationExecutionQueueV1::new(
            "zz-queue-x".to_owned(),
            plan.reference()?,
            "account-x".to_owned(),
            record,
            0,
            0,
            Quantity::from_units(1)?,
            Quantity::from_units(0)?,
            Quantity::from_units(1)?,
            1,
            0,
            None,
            TerminationQueueStatusV1::Queued,
        )?;
        let mut queues = snapshot.queues().to_vec();
        queues.push(queue_y);
        queues.push(queue_x);
        let sorted = TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            queues,
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            vec![base.clone(), extra.clone()],
        )?;
        assert_eq!(sorted.quotes()[0].quote_id(), extra.quote_id());
        assert_eq!(sorted.quotes()[1].quote_id(), base.quote_id());
        assert_eq!(sorted.queues()[0].account_id(), "account-a");
        assert_eq!(sorted.queues()[1].account_id(), "account-x");
        assert_eq!(sorted.queues()[2].account_id(), "account-y");
        let encoded = encode_termination_store_snapshot(&sorted)?;
        let mut unsorted_root: serde_json::Value = serde_json::from_str(&encoded)?;
        let queues = unsorted_root["queues"]
            .as_array_mut()
            .ok_or("queues is not an array")?;
        queues.swap(0, 1);
        assert!(
            decode_termination_store_snapshot(&serde_json::to_string(&unsorted_root)?).is_err()
        );
        assert_eq!(
            decode_termination_store_snapshot(&encoded)?.quotes()[0].quote_id(),
            extra.quote_id()
        );
        Ok(())
    }

    #[test]
    fn every_category_rejects_duplicate_identities() -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = fixture()?;
        let mut records = snapshot.price_records().to_vec();
        records.push(records[0].clone());
        assert!(TerminationStoreSnapshotV1::new(
            records,
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            snapshot.queues().to_vec(),
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());

        let mut plans = snapshot.plans().to_vec();
        plans.push(plans[0].clone());
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            plans,
            snapshot.settlement_entries().to_vec(),
            snapshot.queues().to_vec(),
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());

        let mut entries = snapshot.settlement_entries().to_vec();
        entries.push(entries[0].clone());
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            entries,
            snapshot.queues().to_vec(),
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());

        let mut queues = snapshot.queues().to_vec();
        queues.push(queues[0].clone());
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            queues,
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());

        let mut batches = snapshot.batches().to_vec();
        batches.push(batches[0].clone());
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            snapshot.queues().to_vec(),
            batches,
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());

        let mut cashflows = snapshot.cashflows().to_vec();
        cashflows.push(cashflows[0].clone());
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            snapshot.queues().to_vec(),
            snapshot.batches().to_vec(),
            cashflows,
            snapshot.quotes().to_vec(),
        )
        .is_err());

        let mut quotes = snapshot.quotes().to_vec();
        quotes.push(quotes[0].clone());
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            snapshot.queues().to_vec(),
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            quotes,
        )
        .is_err());
        Ok(())
    }

    #[test]
    fn orphan_batch_and_queue_progress_are_rejected() -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = fixture()?;
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            Vec::new(),
            snapshot.queues().to_vec(),
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());

        let plan = &snapshot.plans()[0];
        let record = &snapshot.price_records()[0];
        let quote = &snapshot.quotes()[0];
        let orphan_queue = TerminationExecutionQueueV1::new(
            "orphan-queue".to_owned(),
            plan.reference()?,
            "account-b".to_owned(),
            record,
            0,
            1,
            Quantity::from_units(1)?,
            Quantity::from_units(1)?,
            Quantity::from_units(0)?,
            2,
            1,
            Some(quote.quote_id().to_owned()),
            TerminationQueueStatusV1::Settled,
        )?;
        let mut queues = snapshot.queues().to_vec();
        queues.push(orphan_queue);
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            queues,
            snapshot.batches().to_vec(),
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());
        Ok(())
    }

    #[test]
    fn self_valid_batch_with_wrong_cashflow_payload_fails_aggregate_closure(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = fixture()?;
        let source = &snapshot.batches()[0];
        let mismatched = TerminationExecutionBatchV1::new(
            source.batch_id().to_owned(),
            source.plan().clone(),
            TerminationBatchQuoteRefV1::from_quote(&snapshot.quotes()[0])?,
            source.account_id().to_owned(),
            source.batch_sequence(),
            source.settlement_game_day(),
            source.state_generation(),
            source.market_evidence_hash().to_owned(),
            source.termination_batch_identity_hash().to_owned(),
            source.batch_quantity(),
            source.batch_notional(),
            source.reference_price(),
            source.cashflow_version(),
            "0".repeat(64),
            source.settlement_cashflow_id().to_owned(),
            source.ledger_transaction_id().to_owned(),
            source.idempotency_key().to_owned(),
            TerminationExecutionBatchStatusV1::Committed,
        )?;
        assert!(TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            snapshot.settlement_entries().to_vec(),
            snapshot.queues().to_vec(),
            vec![mismatched],
            snapshot.cashflows().to_vec(),
            snapshot.quotes().to_vec(),
        )
        .is_err());
        Ok(())
    }

    #[test]
    fn state_hash_binds_complete_settlement_result_payload(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = fixture()?;
        let source = snapshot.settlement_entries()[0].command();
        let command = TerminationSettlementCommandV1::new(
            "recovery-key".to_owned(),
            source.account_id().to_owned(),
            source.company_id().to_owned(),
            source.instrument_id().to_owned(),
            source.plan_id().to_owned(),
            source.quote_id().to_owned(),
            source.quote_hash().to_owned(),
            source.expected_company_state_hash().to_owned(),
            source.expected_market_evidence_hash().to_owned(),
            source.expected_generation_id(),
            source.settlement_game_day(),
            source.state_generation(),
        )?;
        let result_a =
            TerminationSettlementResultV1::recovery_required("owner evidence a".to_owned())?;
        let result_b =
            TerminationSettlementResultV1::recovery_required("owner evidence b".to_owned())?;
        let entry_a = TerminationStoreSettlementEntryV1::new(command.clone(), result_a);
        let entry_b = TerminationStoreSettlementEntryV1::new(command, result_b);
        let snapshot_a = TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            vec![entry_a],
            Vec::new(),
            Vec::new(),
            Vec::new(),
            snapshot.quotes().to_vec(),
        )?;
        let snapshot_b = TerminationStoreSnapshotV1::new(
            snapshot.price_records().to_vec(),
            snapshot.plans().to_vec(),
            vec![entry_b],
            Vec::new(),
            Vec::new(),
            Vec::new(),
            snapshot.quotes().to_vec(),
        )?;
        assert_ne!(
            snapshot_a.settlement_entries()[0]
                .result()
                .recompute_hash()?,
            snapshot_b.settlement_entries()[0]
                .result()
                .recompute_hash()?
        );
        assert_ne!(snapshot_a.state_hash(), snapshot_b.state_hash());
        let encoded = encode_termination_store_snapshot(&snapshot_a)?;
        assert!(decode_termination_store_snapshot(
            &encoded.replace("owner evidence a", "owner evidence b")
        )
        .is_err());
        Ok(())
    }

    #[test]
    fn queue_order_uses_numeric_plan_length_across_decimal_boundary(
    ) -> Result<(), Box<dyn std::error::Error>> {
        const FIXTURE: &str =
            include_str!("../../../fixtures/settlement/termination-queue-order-v1.properties");
        let short_plan = fixture_value(FIXTURE, "ShortPlanId")?;
        let long_plan = fixture_value(FIXTURE, "LongPlanId")?;
        let short_account = fixture_value(FIXTURE, "ShortAccountId")?;
        let long_account = fixture_value(FIXTURE, "LongAccountId")?;
        let expected_first = fixture_value(FIXTURE, "ExpectedFirstPlanId")?;
        let expected_second = fixture_value(FIXTURE, "ExpectedSecondPlanId")?;
        let mut values = [
            queue_order_key_parts(long_plan, long_account),
            queue_order_key_parts(short_plan, short_account),
        ];
        values.sort();
        assert_eq!(values[0].1, expected_first);
        assert_eq!(values[1].1, expected_second);
        Ok(())
    }

    fn fixture_value<'a>(
        source: &'a str,
        key: &str,
    ) -> Result<&'a str, Box<dyn std::error::Error>> {
        source
            .lines()
            .filter_map(|line| line.split_once('='))
            .find_map(|(name, value)| (name == key).then_some(value))
            .ok_or_else(|| format!("missing fixture key: {key}").into())
    }
}
