//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-settlement/src/termination_store_snapshot_codec.rs
//! Crate：sxb-settlement
//!
//! 职责：
//!   严格编解码完整 termination-store 快照并验证全部子对象及根状态哈希；固定种子损坏输入
//!   必须拒绝或逐字规范往返，不得 panic 或静默归一化。
//!
//! 边界与不变量：
//!   只处理内存 JSON，不发布 StateStore，也不执行 settlement。
//!
//! 已知风险：
//!   排序、去重和跨对象引用必须与 owner 构造器保持一致。
//!
//! 最近修改：2026-12-22 23:11:17 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};

use super::{
    decode_termination_execution_batch, decode_termination_execution_batch_binary,
    decode_termination_execution_plan, decode_termination_execution_plan_binary,
    decode_termination_execution_queue, decode_termination_execution_queue_binary,
    decode_termination_liquidity_quote, decode_termination_liquidity_quote_binary,
    decode_termination_price_record, decode_termination_price_record_binary,
    decode_termination_settlement_cashflow, decode_termination_settlement_cashflow_binary,
    decode_termination_settlement_command, decode_termination_settlement_command_binary,
    decode_termination_settlement_result, decode_termination_settlement_result_binary,
    encode_termination_execution_batch, encode_termination_execution_batch_binary,
    encode_termination_execution_plan, encode_termination_execution_plan_binary,
    encode_termination_execution_queue, encode_termination_execution_queue_binary,
    encode_termination_liquidity_quote, encode_termination_liquidity_quote_binary,
    encode_termination_price_record, encode_termination_price_record_binary,
    encode_termination_settlement_cashflow, encode_termination_settlement_cashflow_binary,
    encode_termination_settlement_command, encode_termination_settlement_command_binary,
    encode_termination_settlement_result, encode_termination_settlement_result_binary,
    SettlementError, TerminationBatchQuoteRefV1, TerminationCashflowQuoteRefV1,
    TerminationExecutionBatchV1, TerminationExecutionPlanV1, TerminationExecutionQueueV1,
    TerminationLiquidityQuoteV1, TerminationPriceRecordV1, TerminationSettlementCashflowV1,
    TerminationStoreSettlementEntryV1, TerminationStoreSnapshotV1,
};

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;
const MAX_CANONICAL_BYTES: usize = 64 * 1024 * 1024;

/// 把完整 termination-store 快照编码为精确规范 JSON。
pub fn encode_termination_store_snapshot(
    snapshot: &TerminationStoreSnapshotV1,
) -> Result<String, SettlementError> {
    let mut dto = StoreSnapshotDto {
        schema_version: SCHEMA_VERSION,
        canonical_encoding_version: CANONICAL_ENCODING_VERSION,
        quotes: Vec::with_capacity(snapshot.quotes().len()),
        price_records: Vec::with_capacity(snapshot.price_records().len()),
        plans: Vec::with_capacity(snapshot.plans().len()),
        queues: Vec::with_capacity(snapshot.queues().len()),
        batches: Vec::with_capacity(snapshot.batches().len()),
        cashflows: Vec::with_capacity(snapshot.cashflows().len()),
        settlement_entries: Vec::with_capacity(snapshot.settlement_entries().len()),
        state_hash: snapshot.state_hash().to_owned(),
    };
    for value in snapshot.quotes() {
        dto.quotes.push(encode_termination_liquidity_quote(value)?);
    }
    for value in snapshot.price_records() {
        dto.price_records
            .push(encode_termination_price_record(value)?);
    }
    for value in snapshot.plans() {
        dto.plans.push(encode_termination_execution_plan(value)?);
    }
    for value in snapshot.queues() {
        dto.queues.push(encode_termination_execution_queue(value)?);
    }
    for value in snapshot.batches() {
        dto.batches.push(encode_termination_execution_batch(value)?);
    }
    for value in snapshot.cashflows() {
        dto.cashflows
            .push(encode_termination_settlement_cashflow(value)?);
    }
    for value in snapshot.settlement_entries() {
        dto.settlement_entries.push(encode_settlement_entry(value)?);
    }
    let encoded = serde_json::to_string(&dto).map_err(|failure| {
        SettlementError::new(format!(
            "termination-store snapshot encoding failed: {failure}"
        ))
    })?;
    if encoded.len() > MAX_CANONICAL_BYTES {
        return Err(SettlementError::new(
            "termination store snapshot exceeds the 64 MiB canonical limit",
        ));
    }
    Ok(encoded)
}

/// 解码并验证一份精确规范的完整 termination-store 快照。
pub fn decode_termination_store_snapshot(
    source: &str,
) -> Result<TerminationStoreSnapshotV1, SettlementError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(SettlementError::new(
            "termination store snapshot exceeds the 64 MiB canonical limit",
        ));
    }
    let dto: StoreSnapshotDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!(
            "termination-store snapshot JSON decoding failed: {failure}"
        ))
    })?;
    if dto.schema_version != SCHEMA_VERSION
        || dto.canonical_encoding_version != CANONICAL_ENCODING_VERSION
    {
        return Err(SettlementError::new(
            "termination-store snapshot schema version mismatch",
        ));
    }

    let quotes = dto
        .quotes
        .iter()
        .map(|value| decode_termination_liquidity_quote(value))
        .collect::<Result<Vec<_>, _>>()?;
    let quote_by_id = index_quotes(&quotes)?;

    let price_records = dto
        .price_records
        .iter()
        .map(|value| decode_termination_price_record(value))
        .collect::<Result<Vec<_>, _>>()?;
    let record_by_id = index_records(&price_records)?;

    let plans = dto
        .plans
        .iter()
        .map(|value| {
            let plan = decode_termination_execution_plan(
                value,
                required_record_from_json(value, &record_by_id)?,
            )?;
            Ok(plan)
        })
        .collect::<Result<Vec<_>, SettlementError>>()?;
    let plan_by_id = index_plans(&plans)?;
    validate_quote_references(&quotes, &plan_by_id, &record_by_id)?;

    let queues = dto
        .queues
        .iter()
        .map(|value| decode_queue(value, &plan_by_id, &record_by_id))
        .collect::<Result<Vec<_>, _>>()?;

    let batches = dto
        .batches
        .iter()
        .map(|value| decode_batch(value, &plan_by_id, &quote_by_id))
        .collect::<Result<Vec<_>, _>>()?;

    let cashflows = dto
        .cashflows
        .iter()
        .map(|value| decode_cashflow(value, &plan_by_id, &record_by_id, &quote_by_id))
        .collect::<Result<Vec<_>, _>>()?;

    let settlement_entries = dto
        .settlement_entries
        .iter()
        .map(|value| decode_settlement_entry(value))
        .collect::<Result<Vec<_>, _>>()?;

    let snapshot = TerminationStoreSnapshotV1::new(
        price_records,
        plans,
        settlement_entries,
        queues,
        batches,
        cashflows,
        quotes,
    )?;
    if snapshot.state_hash() != dto.state_hash {
        return Err(SettlementError::new(
            "termination store snapshot hash mismatch",
        ));
    }
    if encode_termination_store_snapshot(&snapshot)? != source {
        return Err(SettlementError::new(
            "termination store snapshot is not canonical JSON",
        ));
    }
    Ok(snapshot)
}

/// 把完整 termination-store 快照编码为版本化二进制快照。
pub fn encode_termination_store_snapshot_binary(
    snapshot: &TerminationStoreSnapshotV1,
) -> Result<Vec<u8>, SettlementError> {
    let mut dto = StoreSnapshotBinaryDto {
        schema_version: SCHEMA_VERSION,
        canonical_encoding_version: CANONICAL_ENCODING_VERSION,
        quotes: Vec::with_capacity(snapshot.quotes().len()),
        price_records: Vec::with_capacity(snapshot.price_records().len()),
        plans: Vec::with_capacity(snapshot.plans().len()),
        queues: Vec::with_capacity(snapshot.queues().len()),
        batches: Vec::with_capacity(snapshot.batches().len()),
        cashflows: Vec::with_capacity(snapshot.cashflows().len()),
        settlement_entries: Vec::with_capacity(snapshot.settlement_entries().len()),
        state_hash: snapshot.state_hash().to_owned(),
    };
    for value in snapshot.quotes() {
        dto.quotes
            .push(encode_termination_liquidity_quote_binary(value)?);
    }
    for value in snapshot.price_records() {
        dto.price_records
            .push(encode_termination_price_record_binary(value)?);
    }
    for value in snapshot.plans() {
        dto.plans
            .push(encode_termination_execution_plan_binary(value)?);
    }
    for value in snapshot.queues() {
        dto.queues
            .push(encode_termination_execution_queue_binary(value)?);
    }
    for value in snapshot.batches() {
        dto.batches
            .push(encode_termination_execution_batch_binary(value)?);
    }
    for value in snapshot.cashflows() {
        dto.cashflows
            .push(encode_termination_settlement_cashflow_binary(value)?);
    }
    for value in snapshot.settlement_entries() {
        dto.settlement_entries.push(SettlementEntryBinaryDto {
            command: encode_termination_settlement_command_binary(value.command())?,
            result: encode_termination_settlement_result_binary(value.result())?,
        });
    }
    encode_binary_snapshot(
        BinarySnapshotKind::TerminationStore,
        &dto,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "termination-store binary snapshot encoding failed: {failure}"
        ))
    })
}

/// 严格解码版本化二进制 termination-store 快照并复核全部子对象引用和根哈希。
pub fn decode_termination_store_snapshot_binary(
    source: &[u8],
) -> Result<TerminationStoreSnapshotV1, SettlementError> {
    let dto: StoreSnapshotBinaryDto = decode_binary_snapshot(
        BinarySnapshotKind::TerminationStore,
        source,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        SettlementError::new(format!(
            "termination-store binary snapshot decoding failed: {failure}"
        ))
    })?;
    if dto.schema_version != SCHEMA_VERSION
        || dto.canonical_encoding_version != CANONICAL_ENCODING_VERSION
    {
        return Err(SettlementError::new(
            "termination-store snapshot schema version mismatch",
        ));
    }
    let quotes = dto
        .quotes
        .iter()
        .map(|value| decode_termination_liquidity_quote_binary(value))
        .collect::<Result<Vec<_>, _>>()?;
    let quote_by_id = index_quotes(&quotes)?;
    let price_records = dto
        .price_records
        .iter()
        .map(|value| decode_termination_price_record_binary(value))
        .collect::<Result<Vec<_>, _>>()?;
    let record_by_id = index_records(&price_records)?;
    let plans = dto
        .plans
        .iter()
        .map(|value| {
            let record_id = super::termination_execution_plan_codec::binary_price_record_id(value)?;
            let record = required(&record_by_id, &record_id, "price record")?;
            decode_termination_execution_plan_binary(value, record)
        })
        .collect::<Result<Vec<_>, SettlementError>>()?;
    let plan_by_id = index_plans(&plans)?;
    validate_quote_references(&quotes, &plan_by_id, &record_by_id)?;
    let queues = dto
        .queues
        .iter()
        .map(|value| {
            let (plan_id, record_id) =
                super::termination_execution_queue_codec::binary_reference(value)?;
            let plan = required(&plan_by_id, &plan_id, "execution plan")?;
            let record = required(&record_by_id, &record_id, "price record")?;
            decode_termination_execution_queue_binary(value, &plan.reference()?, record)
        })
        .collect::<Result<Vec<_>, SettlementError>>()?;
    let batches = dto
        .batches
        .iter()
        .map(|value| {
            let (plan_id, quote_id) =
                super::termination_execution_batch_codec::binary_reference(value)?;
            let plan = required(&plan_by_id, &plan_id, "execution plan")?;
            let quote = required(&quote_by_id, &quote_id, "liquidity quote")?;
            decode_termination_execution_batch_binary(
                value,
                &plan.reference()?,
                &TerminationBatchQuoteRefV1::from_quote(quote)?,
            )
        })
        .collect::<Result<Vec<_>, SettlementError>>()?;
    let cashflows = dto
        .cashflows
        .iter()
        .map(|value| {
            let (plan_id, record_id, quote_id) =
                super::termination_settlement_cashflow_codec::binary_reference(value)?;
            let plan = required(&plan_by_id, &plan_id, "execution plan")?;
            let record = required(&record_by_id, &record_id, "price record")?;
            let quote = required(&quote_by_id, &quote_id, "liquidity quote")?;
            decode_termination_settlement_cashflow_binary(
                value,
                &plan.reference()?,
                record,
                &TerminationCashflowQuoteRefV1::from_quote(quote)?,
            )
        })
        .collect::<Result<Vec<_>, SettlementError>>()?;
    let settlement_entries = dto
        .settlement_entries
        .iter()
        .map(|value| {
            Ok(TerminationStoreSettlementEntryV1::new(
                decode_termination_settlement_command_binary(&value.command)?,
                decode_termination_settlement_result_binary(&value.result)?,
            ))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = TerminationStoreSnapshotV1::new(
        price_records,
        plans,
        settlement_entries,
        queues,
        batches,
        cashflows,
        quotes,
    )?;
    if snapshot.state_hash() != dto.state_hash {
        return Err(SettlementError::new(
            "termination store snapshot hash mismatch",
        ));
    }
    Ok(snapshot)
}

fn required_record_from_json<'a>(
    source: &str,
    records: &'a BTreeMap<&'a str, &'a TerminationPriceRecordV1>,
) -> Result<&'a TerminationPriceRecordV1, SettlementError> {
    #[derive(Deserialize)]
    struct PlanReference {
        termination_price_record_id: String,
    }
    let reference: PlanReference = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!(
            "execution-plan reference decoding failed: {failure}"
        ))
    })?;
    required(
        records,
        &reference.termination_price_record_id,
        "price record",
    )
}

fn decode_queue(
    source: &str,
    plans: &BTreeMap<&str, &TerminationExecutionPlanV1>,
    records: &BTreeMap<&str, &TerminationPriceRecordV1>,
) -> Result<TerminationExecutionQueueV1, SettlementError> {
    #[derive(Deserialize)]
    struct QueueReference {
        plan_id: String,
        price_record_id: String,
    }
    let reference: QueueReference = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!(
            "execution-queue reference decoding failed: {failure}"
        ))
    })?;
    let plan = required(plans, &reference.plan_id, "execution plan")?;
    let record = required(records, &reference.price_record_id, "price record")?;
    decode_termination_execution_queue(source, &plan.reference()?, record)
}

fn decode_batch(
    source: &str,
    plans: &BTreeMap<&str, &TerminationExecutionPlanV1>,
    quotes: &BTreeMap<&str, &TerminationLiquidityQuoteV1>,
) -> Result<TerminationExecutionBatchV1, SettlementError> {
    #[derive(Deserialize)]
    struct BatchReference {
        plan_id: String,
        quote_id: String,
    }
    let reference: BatchReference = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!(
            "execution-batch reference decoding failed: {failure}"
        ))
    })?;
    let plan = required(plans, &reference.plan_id, "execution plan")?;
    let quote = required(quotes, &reference.quote_id, "liquidity quote")?;
    decode_termination_execution_batch(
        source,
        &plan.reference()?,
        &TerminationBatchQuoteRefV1::from_quote(quote)?,
    )
}

fn decode_cashflow(
    source: &str,
    plans: &BTreeMap<&str, &TerminationExecutionPlanV1>,
    records: &BTreeMap<&str, &TerminationPriceRecordV1>,
    quotes: &BTreeMap<&str, &TerminationLiquidityQuoteV1>,
) -> Result<TerminationSettlementCashflowV1, SettlementError> {
    #[derive(Deserialize)]
    struct CashflowReference {
        plan_id: String,
        termination_price_record_id: String,
        quote_id: String,
    }
    let reference: CashflowReference = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!(
            "settlement-cashflow reference decoding failed: {failure}"
        ))
    })?;
    let plan = required(plans, &reference.plan_id, "execution plan")?;
    let record = required(
        records,
        &reference.termination_price_record_id,
        "price record",
    )?;
    let quote = required(quotes, &reference.quote_id, "liquidity quote")?;
    decode_termination_settlement_cashflow(
        source,
        &plan.reference()?,
        record,
        &TerminationCashflowQuoteRefV1::from_quote(quote)?,
    )
}

fn encode_settlement_entry(
    value: &TerminationStoreSettlementEntryV1,
) -> Result<String, SettlementError> {
    serde_json::to_string(&SettlementEntryDto {
        command: encode_termination_settlement_command(value.command())?,
        result: encode_termination_settlement_result(value.result())?,
    })
    .map_err(|failure| SettlementError::new(format!("settlement-entry encoding failed: {failure}")))
}

fn decode_settlement_entry(
    source: &str,
) -> Result<TerminationStoreSettlementEntryV1, SettlementError> {
    let dto: SettlementEntryDto = serde_json::from_str(source).map_err(|failure| {
        SettlementError::new(format!("settlement-entry JSON decoding failed: {failure}"))
    })?;
    let entry = TerminationStoreSettlementEntryV1::new(
        decode_termination_settlement_command(&dto.command)?,
        decode_termination_settlement_result(&dto.result)?,
    );
    if encode_settlement_entry(&entry)? != source {
        return Err(SettlementError::new(
            "termination settlement entry is not canonical JSON",
        ));
    }
    Ok(entry)
}

fn index_records(
    values: &[TerminationPriceRecordV1],
) -> Result<BTreeMap<&str, &TerminationPriceRecordV1>, SettlementError> {
    let mut result = BTreeMap::new();
    for value in values {
        if result.insert(value.record_id(), value).is_some() {
            return Err(SettlementError::new("duplicate termination price record"));
        }
    }
    Ok(result)
}

fn index_plans(
    values: &[TerminationExecutionPlanV1],
) -> Result<BTreeMap<&str, &TerminationExecutionPlanV1>, SettlementError> {
    let mut result = BTreeMap::new();
    for value in values {
        if result.insert(value.plan_id(), value).is_some() {
            return Err(SettlementError::new("duplicate termination plan"));
        }
    }
    Ok(result)
}

fn index_quotes(
    values: &[TerminationLiquidityQuoteV1],
) -> Result<BTreeMap<&str, &TerminationLiquidityQuoteV1>, SettlementError> {
    let mut result = BTreeMap::new();
    for value in values {
        if result.insert(value.quote_id(), value).is_some() {
            return Err(SettlementError::new("duplicate termination quote"));
        }
    }
    Ok(result)
}

fn validate_quote_references(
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

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct StoreSnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    quotes: Vec<String>,
    price_records: Vec<String>,
    plans: Vec<String>,
    queues: Vec<String>,
    batches: Vec<String>,
    cashflows: Vec<String>,
    settlement_entries: Vec<String>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct SettlementEntryDto {
    command: String,
    result: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct StoreSnapshotBinaryDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    quotes: Vec<Vec<u8>>,
    price_records: Vec<Vec<u8>>,
    plans: Vec<Vec<u8>>,
    queues: Vec<Vec<u8>>,
    batches: Vec<Vec<u8>>,
    cashflows: Vec<Vec<u8>>,
    settlement_entries: Vec<SettlementEntryBinaryDto>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct SettlementEntryBinaryDto {
    command: Vec<u8>,
    result: Vec<u8>,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settlement_codec_corruption_matrix::{canonical_round_trip, exercise_codec};
    use serde_json::Value;
    use std::error::Error;

    const SNAPSHOT_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");
    const SNAPSHOT_HASH: &str = "0fbdd4ff15b4ee75e719d845839219fd4106428fe05cc79c1b28c8d80b56a9f5";
    const EMPTY_HASH: &str = "b7652e1a7163bbec00bef5576ccafe04efd608087ce8f03dfbd5475b2c581ba1";

    fn first_string<'a>(root: &'a Value, field: &str) -> Result<&'a str, Box<dyn Error>> {
        root.get(field)
            .and_then(Value::as_array)
            .and_then(|values| values.first())
            .and_then(Value::as_str)
            .ok_or_else(|| format!("fixture field {field} has no first string").into())
    }

    #[test]
    fn store_and_nested_codecs_stay_canonical_or_reject_fixed_seed_corruption(
    ) -> Result<(), Box<dyn Error>> {
        let snapshot_source = SNAPSHOT_JSON.trim_end_matches(['\r', '\n']);
        exercise_codec("store-snapshot", snapshot_source, |source| {
            canonical_round_trip(
                decode_termination_store_snapshot(source),
                encode_termination_store_snapshot,
            )
        })?;

        let root: Value = serde_json::from_str(snapshot_source)?;
        let quote_source = first_string(&root, "quotes")?;
        let record_source = first_string(&root, "price_records")?;
        let plan_source = first_string(&root, "plans")?;
        let queue_source = first_string(&root, "queues")?;
        let batch_source = first_string(&root, "batches")?;
        let cashflow_source = first_string(&root, "cashflows")?;

        exercise_codec("liquidity-quote", quote_source, |source| {
            canonical_round_trip(
                decode_termination_liquidity_quote(source),
                encode_termination_liquidity_quote,
            )
        })?;
        exercise_codec("price-record", record_source, |source| {
            canonical_round_trip(
                decode_termination_price_record(source),
                encode_termination_price_record,
            )
        })?;
        let record = decode_termination_price_record(record_source)?;
        let plan = decode_termination_execution_plan(plan_source, &record)?;
        let plan_reference = plan.reference()?;
        exercise_codec("execution-plan", plan_source, |source| {
            canonical_round_trip(
                decode_termination_execution_plan(source, &record),
                encode_termination_execution_plan,
            )
        })?;
        exercise_codec("execution-queue", queue_source, |source| {
            canonical_round_trip(
                decode_termination_execution_queue(source, &plan_reference, &record),
                encode_termination_execution_queue,
            )
        })?;
        let quote = decode_termination_liquidity_quote(quote_source)?;
        let batch_reference = TerminationBatchQuoteRefV1::from_quote(&quote)?;
        exercise_codec("execution-batch", batch_source, |source| {
            canonical_round_trip(
                decode_termination_execution_batch(source, &plan_reference, &batch_reference),
                encode_termination_execution_batch,
            )
        })?;
        let cashflow_reference = TerminationCashflowQuoteRefV1::from_quote(&quote)?;
        exercise_codec("settlement-cashflow", cashflow_source, |source| {
            canonical_round_trip(
                decode_termination_settlement_cashflow(
                    source,
                    &plan_reference,
                    &record,
                    &cashflow_reference,
                ),
                encode_termination_settlement_cashflow,
            )
        })?;

        let entry: Value = serde_json::from_str(first_string(&root, "settlement_entries")?)?;
        let command = entry["command"]
            .as_str()
            .ok_or("fixture settlement entry command is missing")?;
        let result = entry["result"]
            .as_str()
            .ok_or("fixture settlement entry result is missing")?;
        exercise_codec("settlement-command", command, |source| {
            canonical_round_trip(
                decode_termination_settlement_command(source),
                encode_termination_settlement_command,
            )
        })?;
        exercise_codec("settlement-result", result, |source| {
            canonical_round_trip(
                decode_termination_settlement_result(source),
                encode_termination_settlement_result,
            )
        })?;
        Ok(())
    }

    #[test]
    fn settlement_entry_codec_stays_canonical_or_rejects_fixed_seed_corruption(
    ) -> Result<(), Box<dyn Error>> {
        let root: Value = serde_json::from_str(SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
        let entry = first_string(&root, "settlement_entries")?;
        exercise_codec("settlement-entry", entry, |source| {
            canonical_round_trip(decode_settlement_entry(source), encode_settlement_entry)
        })
    }

    #[test]
    fn complete_snapshot_matches_java_canonical_fixture() -> Result<(), Box<dyn std::error::Error>>
    {
        let source = SNAPSHOT_JSON.trim_end_matches(['\r', '\n']);
        let snapshot = decode_termination_store_snapshot(source)?;
        assert_eq!(snapshot.state_hash(), SNAPSHOT_HASH);
        assert_eq!(encode_termination_store_snapshot(&snapshot)?, source);
        assert_eq!(snapshot.quotes().len(), 1);
        assert_eq!(snapshot.price_records().len(), 1);
        assert_eq!(snapshot.plans().len(), 1);
        assert_eq!(snapshot.queues().len(), 1);
        assert_eq!(snapshot.batches().len(), 1);
        assert_eq!(snapshot.cashflows().len(), 1);
        assert_eq!(snapshot.settlement_entries().len(), 1);
        assert_eq!(
            snapshot.quotes()[0].quote_hash(),
            "d5097448e47fd80ef73bc62814722764100aaf7e5203577148231c9539902c15"
        );
        assert_eq!(
            snapshot.settlement_entries()[0].command().command_hash(),
            "37bec8a0c97a59cfbd9beb5b9aad176f97c3986ffcb88cdd1b06e74bda54d142"
        );
        assert_eq!(
            snapshot.settlement_entries()[0].result().recompute_hash()?,
            "7f43f02ab3a662d224740d9bc69438f996b105acfb8bfe99d75f899852adbfe1"
        );
        Ok(())
    }

    #[test]
    fn empty_snapshot_round_trips_with_java_hash() -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = TerminationStoreSnapshotV1::empty()?;
        assert_eq!(snapshot.state_hash(), EMPTY_HASH);
        let encoded = encode_termination_store_snapshot(&snapshot)?;
        assert_eq!(
            encoded,
            concat!(
                "{\"schema_version\":1,\"canonical_encoding_version\":1,",
                "\"quotes\":[],\"price_records\":[],\"plans\":[],\"queues\":[],",
                "\"batches\":[],\"cashflows\":[],\"settlement_entries\":[],",
                "\"state_hash\":\"b7652e1a7163bbec00bef5576ccafe04efd608087ce8f03dfbd5475b2c581ba1\"}"
            )
        );
        assert_eq!(
            decode_termination_store_snapshot(&encoded)?.state_hash(),
            EMPTY_HASH
        );
        exercise_codec("store-snapshot/empty", &encoded, |source| {
            canonical_round_trip(
                decode_termination_store_snapshot(source),
                encode_termination_store_snapshot,
            )
        })?;
        Ok(())
    }

    #[test]
    fn root_hash_whitespace_unknown_and_duplicate_keys_are_rejected() {
        let source = SNAPSHOT_JSON.trim_end_matches(['\r', '\n']);
        assert!(
            decode_termination_store_snapshot(&source.replace(SNAPSHOT_HASH, &"0".repeat(64)))
                .is_err()
        );
        assert!(decode_termination_store_snapshot(&source.replacen('{', "{ ", 1)).is_err());
        assert!(decode_termination_store_snapshot(&source.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"unexpected\":0",
            1
        ))
        .is_err());
        assert!(decode_termination_store_snapshot(&source.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"schema_version\":1",
            1
        ))
        .is_err());
    }

    #[test]
    fn nested_hash_unknown_reference_and_duplicate_are_rejected(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = SNAPSHOT_JSON.trim_end_matches(['\r', '\n']);
        let quote_hash = "d5097448e47fd80ef73bc62814722764100aaf7e5203577148231c9539902c15";
        assert!(decode_termination_store_snapshot(&source.replacen(
            quote_hash,
            &"1".repeat(64),
            1
        ))
        .is_err());

        let mut root: Value = serde_json::from_str(source)?;
        let mut quote: Value = serde_json::from_str(
            root["quotes"][0]
                .as_str()
                .ok_or("quote child is not a string")?,
        )?;
        quote["unexpected"] = Value::from(0);
        root["quotes"][0] = Value::from(serde_json::to_string(&quote)?);
        assert!(decode_termination_store_snapshot(&serde_json::to_string(&root)?).is_err());

        let mut missing_plan: Value = serde_json::from_str(source)?;
        missing_plan["plans"] = Value::Array(Vec::new());
        assert!(decode_termination_store_snapshot(&serde_json::to_string(&missing_plan)?).is_err());

        let mut duplicate_quote: Value = serde_json::from_str(source)?;
        let quote = duplicate_quote["quotes"][0].clone();
        duplicate_quote["quotes"]
            .as_array_mut()
            .ok_or("quotes is not an array")?
            .push(quote);
        assert!(
            decode_termination_store_snapshot(&serde_json::to_string(&duplicate_quote)?).is_err()
        );
        Ok(())
    }

    #[test]
    fn nested_command_and_result_codecs_match_java() -> Result<(), Box<dyn std::error::Error>> {
        let root: Value = serde_json::from_str(SNAPSHOT_JSON.trim_end_matches(['\r', '\n']))?;
        let entry: Value = serde_json::from_str(
            root["settlement_entries"][0]
                .as_str()
                .ok_or("settlement entry is not a string")?,
        )?;
        let command_source = entry["command"].as_str().ok_or("command is not a string")?;
        let command = decode_termination_settlement_command(command_source)?;
        assert_eq!(
            command.command_hash(),
            "37bec8a0c97a59cfbd9beb5b9aad176f97c3986ffcb88cdd1b06e74bda54d142"
        );
        assert_eq!(
            encode_termination_settlement_command(&command)?,
            command_source
        );
        let result_source = entry["result"].as_str().ok_or("result is not a string")?;
        let result = decode_termination_settlement_result(result_source)?;
        assert_eq!(
            result.status(),
            super::super::TerminationSettlementStatusV1::Applied
        );
        assert_eq!(
            encode_termination_settlement_result(&result)?,
            result_source
        );
        assert!(
            decode_termination_settlement_command(&command_source.replacen(
                command.command_hash(),
                &"2".repeat(64),
                1
            ))
            .is_err()
        );
        assert!(decode_termination_settlement_result(
            &result_source.replacen("APPLIED", "CONFLICT", 1)
        )
        .is_err());
        Ok(())
    }
}
