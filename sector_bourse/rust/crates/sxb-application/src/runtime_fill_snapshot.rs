//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/runtime_fill_snapshot.rs
//! Crate：sxb-application
//!
//! 职责：
//!   保存不可变成交 owner 快照，维护连续市场状态父链、已提交成交记录、共享冲击策略和规范状态哈希，并提供只读导入复用的规范字段入口。
//!
//! 边界与不变量：
//!   只保存内存值，不读写文件、不调用游戏 API、不发布记录，也不拥有物理 generation 键。
//!
//! 已知风险：
//!   市场历史和成交记录必须保持无重复、连续边和稳定排序，否则恢复闭包会失效。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END
use crate::{ApplicationError, ApplicationErrorCode, FillStagedCommitRecordV1};
use std::collections::{HashMap, HashSet};
use sxb_canonical::CanonicalWriter;
use sxb_market::{FillImpactTransitionPolicyV1, FillStagedCommitMarketStateV1};
use sxb_orders::OrderRiskPriority;

const HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_SNAPSHOT_V1";

/// 不可变的已提交成交 owner 快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeFillSnapshotV1 {
    market_history: Vec<FillStagedCommitMarketStateV1>,
    records: Vec<FillStagedCommitRecordV1>,
    impact_transition_policy: FillImpactTransitionPolicyV1,
    state_hash: String,
}

impl RuntimeFillSnapshotV1 {
    /// 严格解码一个独立市场状态对象并包装为单状态只读快照。
    ///
    /// 快照只借用给定来源的共享冲击策略，不发布或修改任何 owner；该入口供只读导入复用现有
    /// 市场状态 codec，不改变生产 schema 或哈希域。
    pub fn from_market_state_json(
        source: &str,
        policy_source: &Self,
    ) -> Result<Self, ApplicationError> {
        let state = crate::runtime_fill_snapshot_codec::decode_market_state(source)?;
        Self::new(
            vec![state],
            Vec::new(),
            policy_source.impact_transition_policy().clone(),
        )
    }

    /// 返回单状态快照所携带市场状态对象的精确规范 JSON。
    ///
    /// 只有恰好包含一个状态和零条记录的包装快照可调用；失败不补默认值。
    pub fn single_market_state_json(&self) -> Result<String, ApplicationError> {
        let state = self
            .market_history()
            .first()
            .ok_or_else(|| failure("market state snapshot history must not be empty"))?;
        if self.market_history().len() != 1 || !self.records().is_empty() {
            return Err(failure(
                "single market state snapshot must contain one state and zero records",
            ));
        }
        crate::runtime_fill_snapshot_codec::encode_market_state(state)
    }

    /// 把共享冲击策略的规范字段写入既有域分离哈希 writer。
    ///
    /// 字段顺序与快照状态哈希完全一致，只做只读校验，不改变生产 schema 或哈希域。
    pub fn append_policy_fields(
        writer: &mut CanonicalWriter,
        snapshot: &Self,
    ) -> Result<(), ApplicationError> {
        append_policy(writer, snapshot.impact_transition_policy())
    }

    /// 把指定市场状态的规范字段写入既有域分离哈希 writer。
    ///
    /// 索引必须落在快照历史内；字段顺序与快照状态哈希完全一致。
    pub fn append_market_state_fields(
        writer: &mut CanonicalWriter,
        snapshot: &Self,
        index: usize,
    ) -> Result<(), ApplicationError> {
        let state = snapshot
            .market_history()
            .get(index)
            .ok_or_else(|| failure("market state index is outside snapshot history"))?;
        append_market_state(writer, state)
    }

    /// 把一条完整成交记录的规范字段写入既有域分离哈希 writer。
    ///
    /// 复用的字段顺序与快照状态哈希完全一致；调用方负责选择只读校验使用的哈希域。
    pub fn append_record_fields(
        writer: &mut CanonicalWriter,
        record: &FillStagedCommitRecordV1,
    ) -> Result<(), ApplicationError> {
        append_record(writer, record)
    }

    /// 创建并校验完整成交 owner 快照。
    pub fn new(
        market_history: Vec<FillStagedCommitMarketStateV1>,
        mut records: Vec<FillStagedCommitRecordV1>,
        impact_transition_policy: FillImpactTransitionPolicyV1,
    ) -> Result<Self, ApplicationError> {
        if market_history.is_empty() {
            return Err(failure("marketHistory must not be empty"));
        }
        for left in 0..market_history.len() {
            for right in left.saturating_add(1)..market_history.len() {
                if market_history[left] == market_history[right] {
                    return Err(failure("marketHistory contains a duplicate state"));
                }
            }
        }
        records.sort_by(|left, right| {
            left.journal_entry()
                .journal_idempotency_key()
                .cmp(right.journal_entry().journal_idempotency_key())
        });
        validate_records(&market_history, &records, &impact_transition_policy)?;
        let mut snapshot = Self {
            market_history,
            records,
            impact_transition_policy,
            state_hash: String::new(),
        };
        snapshot.state_hash = snapshot.compute_hash()?;
        Ok(snapshot)
    }

    /// 返回按父链排序的市场状态历史。
    #[must_use]
    pub fn market_history(&self) -> &[FillStagedCommitMarketStateV1] {
        &self.market_history
    }

    /// 按 journal 幂等键顺序返回成交记录。
    #[must_use]
    pub fn records(&self) -> &[FillStagedCommitRecordV1] {
        &self.records
    }

    /// 返回共享冲击迁移策略。
    #[must_use]
    pub const fn impact_transition_policy(&self) -> &FillImpactTransitionPolicyV1 {
        &self.impact_transition_policy
    }

    /// 返回规范快照状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    fn compute_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = CanonicalWriter::new(HASH_DOMAIN).map_err(map_canonical)?;
        append_policy(&mut writer, &self.impact_transition_policy)?;
        text(&mut writer, &self.market_history.len().to_string())?;
        for state in &self.market_history {
            append_market_state(&mut writer, state)?;
        }
        text(&mut writer, &self.records.len().to_string())?;
        for record in &self.records {
            append_record(&mut writer, record)?;
        }
        Ok(writer.finish_hex())
    }
}

fn validate_records(
    history: &[FillStagedCommitMarketStateV1],
    records: &[FillStagedCommitRecordV1],
    policy: &FillImpactTransitionPolicyV1,
) -> Result<(), ApplicationError> {
    let edge_count = history.len().saturating_sub(1);
    let mut covered = vec![false; edge_count];
    let mut records_by_edge = HashMap::new();
    let mut journal_keys = HashSet::new();
    let mut fill_ids = HashSet::new();
    let generation = history[0].snapshot().generation_id();
    for record in records {
        let journal_key = record.journal_entry().journal_idempotency_key();
        require(
            journal_keys.insert(journal_key.to_owned())
                && fill_ids.insert(record.fill_id().to_owned()),
            "fill snapshot contains duplicate record identity",
        )?;
        require(
            policy == record.impact_transition_policy()
                && policy.policy_hash() == record.impact_transition_policy_hash(),
            "fill snapshot policy differs from record policy",
        )?;
        require(
            record.generation_id().to_string() == generation,
            "fill snapshot generation differs from market history",
        )?;
        let before = index_of(history, record.before_market_state())
            .ok_or_else(|| failure("fill record before-state is absent from history"))?;
        let after = index_of(history, record.after_market_state())
            .ok_or_else(|| failure("fill record after-state is absent from history"))?;
        require(
            before.checked_add(1) == Some(after) && before < covered.len() && !covered[before],
            "fill record market history reference is invalid",
        )?;
        covered[before] = true;
        records_by_edge.insert(before, record);
        record.validate_closure()?;
    }
    for edge in 0..edge_count {
        validate_market_transition(
            &history[edge],
            &history[edge.saturating_add(1)],
            records_by_edge.get(&edge),
        )?;
    }
    Ok(())
}

fn validate_market_transition(
    before: &FillStagedCommitMarketStateV1,
    after: &FillStagedCommitMarketStateV1,
    fill_record: Option<&&FillStagedCommitRecordV1>,
) -> Result<(), ApplicationError> {
    require(
        before.snapshot().instrument_id() == after.snapshot().instrument_id()
            && before.snapshot().generation_id() == after.snapshot().generation_id(),
        "market history transition identity is invalid",
    )?;
    let same_day = before.snapshot().day_id() == after.snapshot().day_id();
    let next_day = after.snapshot().day_id()
        == before
            .snapshot()
            .day_id()
            .checked_add(1)
            .ok_or_else(|| failure("market day overflow"))?;
    require(
        same_day || next_day,
        "market history transition day is invalid",
    )?;
    if same_day {
        require(
            after.day_state().state_version()
                == before
                    .day_state()
                    .state_version()
                    .checked_add(1)
                    .ok_or_else(|| failure("day-state version overflow"))?
                && after.snapshot().state_version()
                    == before
                        .snapshot()
                        .state_version()
                        .checked_add(1)
                        .ok_or_else(|| failure("snapshot version overflow"))?,
            "same-day market version transition is invalid",
        )?;
        require(
            after.participant_context() == before.participant_context(),
            "same-day market transition must preserve participant context",
        )?;
    }
    if let Some(record) = fill_record {
        require(
            same_day
                && record.before_market_state() == before
                && record.after_market_state() == after,
            "fill record transition does not match history",
        )?;
        return Ok(());
    }
    if next_day {
        require(
            after.snapshot().tick() == 0
                && after.day_state().tick_cursor() == 0
                && after.day_state().daily_player_consumed().units() == 0
                && after.snapshot().daily_player_consumed().units() == 0
                && after
                    .day_state()
                    .tick_consumed()
                    .iter()
                    .all(|quantity| quantity.units() == 0),
            "next-day opening state is not empty",
        )?;
        return Ok(());
    }
    let day_close = after.day_state().tick_cursor() == u64::from(after.day_state().ticks_per_day())
        && before.day_state().tick_cursor()
            == u64::from(before.day_state().ticks_per_day().saturating_sub(1))
        && after.snapshot().tick() == before.snapshot().tick()
        && after.snapshot().tick()
            == u64::from(after.day_state().ticks_per_day().saturating_sub(1));
    if day_close {
        require(
            after.day_state().ticks_per_day() == before.day_state().ticks_per_day()
                && after.day_state().tick_budget() == before.day_state().tick_budget()
                && after.day_state().tick_consumed() == before.day_state().tick_consumed()
                && after.day_state().daily_player_consumed()
                    == before.day_state().daily_player_consumed()
                && after.day_state().last_committed_fill_seq()
                    == before.day_state().last_committed_fill_seq()
                && after.snapshot().tick_budget() == before.snapshot().tick_budget()
                && after.snapshot().daily_player_budget()
                    == before.snapshot().daily_player_budget()
                && after.snapshot().daily_player_consumed()
                    == before.snapshot().daily_player_consumed()
                && after.snapshot().clean_mark() == before.snapshot().clean_mark()
                && after.snapshot().bid() == before.snapshot().bid()
                && after.snapshot().ask() == before.snapshot().ask()
                && after.snapshot().spread_bps() == before.snapshot().spread_bps()
                && after.snapshot().effective_spread_bps()
                    == before.snapshot().effective_spread_bps()
                && after.snapshot().lot_size_units() == before.snapshot().lot_size_units()
                && after.snapshot().base_volume_at_open()
                    == before.snapshot().base_volume_at_open()
                && after.snapshot().impact_state_hash() == before.snapshot().impact_state_hash()
                && after.snapshot().impact_state_version()
                    == before.snapshot().impact_state_version()
                && after.snapshot().liquidity_policy_hash()
                    == before.snapshot().liquidity_policy_hash()
                && after.snapshot().market_base_snapshot_hash()
                    == before.snapshot().market_base_snapshot_hash()
                && after.snapshot().participant_liquidity_input_hash()
                    == before.snapshot().participant_liquidity_input_hash()
                && after.impact_state() == before.impact_state()
                && after.instrument_status() == before.instrument_status()
                && after.availability() == before.availability()
                && after.executable_price() == before.executable_price(),
            "market-only day-close transition is inconsistent",
        )?;
        return Ok(());
    }
    let next_tick = before
        .snapshot()
        .tick()
        .checked_add(1)
        .ok_or_else(|| failure("market tick overflow"))?;
    let expected_cursor = before.day_state().tick_cursor().max(next_tick);
    require(
        after.snapshot().tick() == next_tick
            && after.day_state().tick_cursor() == expected_cursor
            && after.day_state().tick_budget() == before.day_state().tick_budget()
            && after.day_state().tick_consumed() == before.day_state().tick_consumed()
            && after.day_state().daily_player_consumed()
                == before.day_state().daily_player_consumed()
            && after.day_state().last_committed_fill_seq()
                == before.day_state().last_committed_fill_seq()
            && after.snapshot().daily_player_consumed()
                == before.snapshot().daily_player_consumed()
            && after.snapshot().clean_mark() == before.snapshot().clean_mark()
            && after.snapshot().bid() == before.snapshot().bid()
            && after.snapshot().ask() == before.snapshot().ask()
            && after.snapshot().spread_bps() == before.snapshot().spread_bps()
            && after.snapshot().effective_spread_bps() == before.snapshot().effective_spread_bps()
            && after.snapshot().lot_size_units() == before.snapshot().lot_size_units()
            && after.snapshot().base_volume_at_open() == before.snapshot().base_volume_at_open()
            && after.snapshot().daily_player_budget() == before.snapshot().daily_player_budget()
            && after.snapshot().market_base_snapshot_hash()
                == before.snapshot().market_base_snapshot_hash()
            && after.snapshot().participant_liquidity_input_hash()
                == before.snapshot().participant_liquidity_input_hash()
            && after.impact_state() == before.impact_state()
            && after.instrument_status() == before.instrument_status()
            && after.availability() == before.availability()
            && after.executable_price() == before.executable_price(),
        "market-only history transition is inconsistent",
    )?;
    require(
        after.participant_context() == before.participant_context(),
        "same-day market tick transition must preserve participant context",
    )
}

fn append_policy(
    writer: &mut CanonicalWriter,
    policy: &FillImpactTransitionPolicyV1,
) -> Result<(), ApplicationError> {
    for value in [
        policy.schema_version().to_string(),
        policy.canonical_encoding_version().to_string(),
        policy.pressure_retention_ppm().ppm().to_string(),
        policy.pressure_per_turnover_bps().minor_units().to_string(),
        policy.player_pressure_cap_bps().minor_units().to_string(),
        policy
            .regime_pressure_target_bps()
            .minor_units()
            .to_string(),
        policy.math_algorithm_version().to_owned(),
        policy.policy_hash().to_owned(),
    ] {
        text(writer, &value)?;
    }
    Ok(())
}

fn append_market_state(
    writer: &mut CanonicalWriter,
    state: &FillStagedCommitMarketStateV1,
) -> Result<(), ApplicationError> {
    text(writer, state.snapshot().snapshot_hash())?;
    text(writer, state.day_state().liquidity_day_state_hash())?;
    text(writer, state.impact_state().impact_state_hash())?;
    text(writer, state.instrument_status().persisted_name())?;
    text(writer, state.availability().persisted_name())?;
    text(writer, &state.executable_price().raw().to_string())?;
    if let Some(context) = state.participant_context() {
        text(writer, context.context_hash())?;
    }
    Ok(())
}

fn append_record(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    for value in [
        record.fill_id().to_owned(),
        record.account_id().to_owned(),
        record.generation_id().to_string(),
        record.impact_transition_policy_hash().to_owned(),
        record.ledger_staging_token_id().to_owned(),
        record.fee().minor_units().to_string(),
        record
            .before_market_state()
            .snapshot()
            .snapshot_hash()
            .to_owned(),
        record
            .after_market_state()
            .snapshot()
            .snapshot_hash()
            .to_owned(),
    ] {
        text(writer, &value)?;
    }
    append_intent(writer, record)?;
    append_proposal(writer, record)?;
    append_remainder(writer, record)?;
    append_journal(writer, record)?;
    append_attribution(writer, record)?;
    append_transaction(writer, record)?;
    append_stage3(writer, record)?;
    Ok(())
}

fn append_intent(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    let intent = record.intent();
    for value in [
        intent.intent_id().to_owned(),
        intent.client_request_id().to_owned(),
        intent.generation_id().to_string(),
        intent.instrument_id().to_owned(),
        intent.side().persisted_name().to_owned(),
        intent.quantity().units().to_string(),
        intent.order_type().persisted_name().to_owned(),
        intent.fill_policy().persisted_name().to_owned(),
    ] {
        text(writer, &value)?;
    }
    append_optional_i64(writer, intent.limit_price().map(|price| price.raw()))?;
    append_optional_i64(writer, intent.trigger_price().map(|price| price.raw()))?;
    append_optional_i64(
        writer,
        intent.protection_bps().map(|value| value.minor_units()),
    )?;
    for value in [
        risk_priority_name(intent.sort_key().risk_priority()).to_owned(),
        intent.sort_key().price_priority().raw().to_string(),
        intent.sort_key().created_moment().to_string(),
        intent.sort_key().sequence_no().to_string(),
        intent.sort_key().order_id().to_owned(),
    ] {
        text(writer, &value)?;
    }
    Ok(())
}

fn append_proposal(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    let proposal = record.proposal();
    for value in [
        proposal.proposal_id().to_owned(),
        proposal.intent_id().to_owned(),
        proposal.generation_id().to_string(),
        proposal.tick().to_string(),
        proposal.executable_quantity().units().to_string(),
        proposal.reference_price().raw().to_string(),
        proposal.fill_price().raw().to_string(),
        proposal.temporary_impact_bps().minor_units().to_string(),
        proposal
            .requested_permanent_impact_bps()
            .minor_units()
            .to_string(),
        proposal
            .realized_permanent_impact_bps()
            .minor_units()
            .to_string(),
    ] {
        text(writer, &value)?;
    }
    append_optional_text(writer, proposal.remainder_instruction_id())?;
    text(writer, proposal.participant_liquidity_input_hash())?;
    text(writer, proposal.market_base_snapshot_hash())
}

fn append_remainder(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    match record.remainder_instruction() {
        None => text(writer, "0"),
        Some(remainder) => {
            text(writer, "1")?;
            for value in [
                remainder.remainder_instruction_id().to_owned(),
                remainder.intent_id().to_owned(),
                remainder.remaining_quantity().units().to_string(),
                remainder.action().persisted_name().to_owned(),
                remainder.reason_code().persisted_name().to_owned(),
            ] {
                text(writer, &value)?;
            }
            Ok(())
        }
    }
}

fn append_journal(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    let journal = record.journal_entry();
    for value in [
        journal.journal_idempotency_key().to_owned(),
        journal.fill_id().to_owned(),
        journal.generation_id().to_string(),
        journal.participant_liquidity_input_hash().to_owned(),
        journal.market_base_snapshot_hash().to_owned(),
        journal.ledger_transaction_id().to_owned(),
        journal.expected_ledger_version().to_string(),
        journal.participant_impact_record_id().to_owned(),
        journal.proposal_id().to_owned(),
    ] {
        text(writer, &value)?;
    }
    append_optional_text(writer, journal.remainder_instruction_id())?;
    for value in [
        journal.fill_quantity().units().to_string(),
        journal.fill_price().raw().to_string(),
        journal.snapshot_before_hash().to_owned(),
        journal.snapshot_after_hash().to_owned(),
        journal.day_state_before_hash().to_owned(),
        journal.day_state_after_hash().to_owned(),
        journal.impact_state_before_hash().to_owned(),
        journal.impact_state_after_hash().to_owned(),
        journal.impact_transition_policy_hash().to_owned(),
    ] {
        text(writer, &value)?;
    }
    append_optional_text(writer, journal.stage3_evidence_hash())
}

fn append_attribution(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    let value = record.attribution_record();
    for field in [
        value.participant_impact_record_id().to_owned(),
        value.fill_id().to_owned(),
        value.generation_id().to_string(),
        value.instrument_id().to_owned(),
        value.tick().to_string(),
        value.day_id().to_string(),
        value.participant_liquidity_input_hash().to_owned(),
        value.market_base_snapshot_hash().to_owned(),
        value.fill_quantity().units().to_string(),
        value.fill_price().raw().to_string(),
        value.tick_consumed_before().units().to_string(),
        value.tick_consumed_after().units().to_string(),
        value.day_consumed_before().units().to_string(),
        value.day_consumed_after().units().to_string(),
        value.permanent_impact_before().minor_units().to_string(),
        value.permanent_impact_after().minor_units().to_string(),
        value.inventory_pressure_before().minor_units().to_string(),
        value.inventory_pressure_after().minor_units().to_string(),
        value.snapshot_before_hash().to_owned(),
        value.snapshot_after_hash().to_owned(),
        value.day_state_before_hash().to_owned(),
        value.day_state_after_hash().to_owned(),
        value.impact_state_before_hash().to_owned(),
        value.impact_state_after_hash().to_owned(),
        value.ledger_transaction_id().to_owned(),
    ] {
        text(writer, &field)?;
    }
    Ok(())
}

fn append_transaction(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    let transaction = record.ledger_transaction();
    for value in [
        transaction.transaction_id().to_owned(),
        transaction.account_id().to_owned(),
        transaction.idempotency_key().to_owned(),
        transaction.tick().to_string(),
        transaction.kind().persisted_name().to_owned(),
        transaction.status().persisted_name().to_owned(),
    ] {
        text(writer, &value)?;
    }
    append_optional_text(writer, transaction.source_event_id())?;
    append_optional_text(writer, transaction.source_business_key())?;
    append_optional_text(writer, transaction.termination_batch_identity_hash())?;
    text(
        writer,
        &transaction
            .settlement_cashflow_version()
            .map_or_else(|| "0".to_owned(), |value| value.to_string()),
    )?;
    text(writer, &transaction.postings().len().to_string())?;
    for posting in transaction.postings() {
        text(writer, posting.account_code().persisted_name())?;
        text(writer, &posting.debit_amount().minor_units().to_string())?;
        text(writer, &posting.credit_amount().minor_units().to_string())?;
        append_optional_text(writer, posting.instrument_id())?;
        append_optional_i64(writer, posting.quantity())?;
        append_optional_text(writer, posting.termination_batch_identity_hash())?;
        text(
            writer,
            &posting
                .settlement_cashflow_version()
                .map_or_else(|| "0".to_owned(), |value| value.to_string()),
        )?;
        append_optional_text(writer, posting.memo_key())?;
    }
    Ok(())
}

fn append_stage3(
    writer: &mut CanonicalWriter,
    record: &FillStagedCommitRecordV1,
) -> Result<(), ApplicationError> {
    match record.stage3_evidence() {
        None => text(writer, "0"),
        Some(evidence) => {
            text(writer, "1")?;
            for value in [
                evidence.account_id().to_owned(),
                evidence.committed_lot_version().to_string(),
                evidence.committed_lot_payload_hash().to_owned(),
                evidence.instrument_id().to_owned(),
                evidence.carrying_amount().minor_units().to_string(),
                evidence.evidence_hash().to_owned(),
            ] {
                text(writer, &value)?;
            }
            append_lots(writer, evidence.committed_lots())?;
            append_lots(writer, evidence.consumed_lots())
        }
    }
}

fn append_lots(
    writer: &mut CanonicalWriter,
    lots: &[sxb_orders::PositionLotV1],
) -> Result<(), ApplicationError> {
    text(writer, &lots.len().to_string())?;
    for lot in lots {
        for value in [
            lot.lot_id().to_owned(),
            lot.instrument_id().to_owned(),
            lot.signed_quantity().to_string(),
            lot.opened_tick().to_string(),
            lot.cost_per_unit().minor_units().to_string(),
            lot.source_fill_id().to_owned(),
        ] {
            text(writer, &value)?;
        }
    }
    Ok(())
}

fn append_optional_text(
    writer: &mut CanonicalWriter,
    value: Option<&str>,
) -> Result<(), ApplicationError> {
    match value {
        None => text(writer, "0"),
        Some(value) => {
            text(writer, "1")?;
            text(writer, value)
        }
    }
}

fn append_optional_i64(
    writer: &mut CanonicalWriter,
    value: Option<i64>,
) -> Result<(), ApplicationError> {
    match value {
        None => text(writer, "0"),
        Some(value) => {
            text(writer, "1")?;
            text(writer, &value.to_string())
        }
    }
}

fn risk_priority_name(value: OrderRiskPriority) -> &'static str {
    match value {
        OrderRiskPriority::RiskReduction => "RISK_REDUCTION",
        OrderRiskPriority::TerminationEligible => "TERMINATION_ELIGIBLE",
        OrderRiskPriority::Normal => "NORMAL",
    }
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ApplicationError> {
    writer.text(value).map_err(map_canonical)
}

fn index_of(
    history: &[FillStagedCommitMarketStateV1],
    target: &FillStagedCommitMarketStateV1,
) -> Option<usize> {
    history.iter().position(|state| state == target)
}

fn map_canonical(error: sxb_canonical::CanonicalError) -> ApplicationError {
    failure(format!("canonical fill snapshot encoding failed: {error}"))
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
