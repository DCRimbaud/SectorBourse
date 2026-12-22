//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_fill_snapshot.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   在隔离的旧快照导入层解析带 `participant_context_payload` 的 fill 快照、组合与单市场状态，
//!   保留只读上下文映射，并按旧协议同时校验上下文感知快照/组合哈希；映射结果可合并为生产市场状态。
//!
//! 边界与不变量：
//!   当前生产成交状态模型不保存参与者上下文；本模块不改变生产 schema、不伪造 live context，
//!   只保留原始规范类型化上下文。无上下文路径直接复用当前强类型解码和编码，不改变既有字节。
//!
//! 失败语义：
//!   任一字段顺序、协议版本、上下文绑定、同日转换连续性、快照哈希或规范 JSON 不一致都拒绝，
//!   不删除 payload、不补默认值、不把损坏数据投影成无上下文快照。
//!
//! 最近修改：2026-12-22 08:10:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::json::{parse_object, JsonObject, JsonValue};
use crate::legacy_json::{
    collapse_transaction_references, encode_delta_history, exact_keys, required_array,
    required_array_mut, required_i64, required_object, required_string, set_integer,
    LegacyLedgerIndex,
};
use crate::legacy_participant_context::{
    decode_legacy_participant_market_context, LegacyParticipantMarketContextV1,
};
use serde::Deserialize;
use std::collections::BTreeMap;
use sxb_application::{
    decode_runtime_fill_snapshot, encode_runtime_fill_snapshot, FillStagedCommitStage3EvidenceV1,
    RuntimeFillSnapshotV1,
};
use sxb_canonical::CanonicalWriter;
use sxb_market::{
    FillImpactTransitionPolicyV1, FillStagedCommitMarketStateV1, ImpactState,
    InstrumentAvailability, InstrumentStatus, LiquidityDayState, LiquiditySnapshot,
};
use sxb_orders::PositionLotV1;
use sxb_types::{Money, Price, Quantity, RateBps, RatePpm};

const ROOT_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state_hash",
    "impact_policy",
    "market_history",
    "journal_records",
    "state_hash",
];
const SNAPSHOT_HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_SNAPSHOT_V1";
const PORTFOLIO_HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_PORTFOLIO_SNAPSHOT_V1";
const MARKET_KEYS: &[&str] = &[
    "snapshot",
    "day_state",
    "impact_state",
    "instrument_status",
    "availability",
    "executable_price_raw",
];
const MARKET_PARTICIPANT_KEYS: &[&str] = &[
    "snapshot",
    "day_state",
    "impact_state",
    "instrument_status",
    "availability",
    "executable_price_raw",
    "participant_context_payload",
];

/// 带可选旧参与者上下文的只读 fill 快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacyFillSnapshotV1 {
    base: RuntimeFillSnapshotV1,
    participant_contexts: Vec<Option<LegacyParticipantMarketContextV1>>,
    state_hash: String,
}

impl LegacyFillSnapshotV1 {
    /// 返回不承载上下文的当前只读基础快照。
    #[must_use]
    pub const fn base(&self) -> &RuntimeFillSnapshotV1 {
        &self.base
    }

    /// 返回与市场历史逐项对齐的旧参与者上下文。
    #[must_use]
    pub fn participant_contexts(&self) -> &[Option<LegacyParticipantMarketContextV1>] {
        &self.participant_contexts
    }

    /// 判断该快照是否至少保留一个非空旧参与者上下文。
    #[must_use]
    pub fn has_participant_contexts(&self) -> bool {
        self.participant_contexts.iter().any(Option::is_some)
    }

    /// 将指定历史状态与已验证上下文合并为生产市场状态。
    pub fn market_state_with_context(
        &self,
        index: usize,
    ) -> Result<FillStagedCommitMarketStateV1, String> {
        let state = self
            .base
            .market_history()
            .get(index)
            .cloned()
            .ok_or_else(|| "market history index is outside the snapshot".to_owned())?;
        state
            .with_participant_context(
                self.participant_contexts
                    .get(index)
                    .cloned()
                    .ok_or_else(|| "participant context index is missing".to_owned())?,
            )
            .map_err(|error| error.to_string())
    }

    /// 将全部历史状态与已验证上下文逐项合并为生产市场状态。
    pub fn market_states_with_context(&self) -> Result<Vec<FillStagedCommitMarketStateV1>, String> {
        (0..self.base.market_history().len())
            .map(|index| self.market_state_with_context(index))
            .collect()
    }

    /// 返回按旧协议计入上下文哈希后的快照状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 编码带规范 `participant_context_payload` 的 v1 fill 快照 JSON。
    pub(crate) fn encode_v1_json(&self) -> Result<String, String> {
        let encoded =
            encode_runtime_fill_snapshot(&self.base).map_err(|error| error.to_string())?;
        let mut object = parse_object(&encoded)
            .map_err(|error| format!("encoded fill snapshot JSON decode failed: {error}"))?;
        replace_string(&mut object, "state_hash", &self.state_hash)?;
        inject_participant_contexts(&mut object, &self.participant_contexts)?;
        Ok(JsonValue::Object(object).to_json_text())
    }

    /// 编码事务引用形态的旧 v2/v4 fill 快照。
    pub(crate) fn encode_referenced_json(
        &self,
        version: u32,
        ledger: &LegacyLedgerIndex,
    ) -> Result<String, String> {
        let mut object = parse_object(&self.encode_v1_json()?)
            .map_err(|error| format!("legacy fill snapshot JSON decode failed: {error}"))?;
        set_integer(
            &mut object,
            "canonical_encoding_version",
            i64::from(version),
        )?;
        if version == 4 {
            let history = required_array(&object, "market_history")?.to_vec();
            object.insert("market_history".to_owned(), encode_delta_history(&history)?);
        }
        collapse_transaction_references(
            required_array_mut(&mut object, "journal_records")?,
            ledger,
        )?;
        Ok(JsonValue::Object(object).to_json_text())
    }

    /// 从已独立验证的基础快照、上下文映射和旧状态哈希重建只读包装。
    pub(crate) fn from_verified_parts(
        base: RuntimeFillSnapshotV1,
        participant_contexts: Vec<Option<LegacyParticipantMarketContextV1>>,
        state_hash: String,
    ) -> Result<Self, String> {
        validate_context_chain(&base, &participant_contexts)?;
        let expected = compute_context_aware_snapshot_hash(&base, &participant_contexts)?;
        if state_hash != expected {
            return Err("participant fill snapshot state_hash mismatch".to_owned());
        }
        Self::from_parts_unchecked(base, participant_contexts, state_hash)
    }

    fn from_parts_unchecked(
        base: RuntimeFillSnapshotV1,
        participant_contexts: Vec<Option<LegacyParticipantMarketContextV1>>,
        state_hash: String,
    ) -> Result<Self, String> {
        if participant_contexts.len() != base.market_history().len() {
            return Err("participant context map length differs from market history".to_owned());
        }
        Ok(Self {
            base,
            participant_contexts,
            state_hash,
        })
    }
}

/// 带可选旧参与者上下文的只读 fill 组合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacyParticipantFillPortfolioV1 {
    base: sxb_application::RuntimeFillPortfolioSnapshotV1,
    markets: BTreeMap<String, LegacyFillSnapshotV1>,
    state_hash: String,
}

impl LegacyParticipantFillPortfolioV1 {
    /// 创建经过基础组合与旧组合哈希共同校验的只读组合。
    pub(crate) fn new(
        primary_instrument_id: String,
        markets: BTreeMap<String, LegacyFillSnapshotV1>,
    ) -> Result<Self, String> {
        let base_markets = markets
            .iter()
            .map(|(instrument_id, fills)| (instrument_id.clone(), fills.base().clone()))
            .collect();
        let base = sxb_application::RuntimeFillPortfolioSnapshotV1::new(
            primary_instrument_id.clone(),
            base_markets,
        )
        .map_err(|error| error.to_string())?;
        let state_hash = compute_legacy_portfolio_hash(&primary_instrument_id, &base, &markets)?;
        Ok(Self {
            base,
            markets,
            state_hash,
        })
    }

    /// 返回当前生产模型可承载的无上下文基础组合视图。
    #[must_use]
    pub const fn base(&self) -> &sxb_application::RuntimeFillPortfolioSnapshotV1 {
        &self.base
    }

    /// 返回逐标的保存的旧 fill 快照与上下文 sidecar。
    #[must_use]
    pub const fn markets(&self) -> &BTreeMap<String, LegacyFillSnapshotV1> {
        &self.markets
    }

    /// 返回按旧协议计入各 lane 上下文哈希后的组合哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 编码 v1 规范组合 JSON，保留所有非空旧参与者上下文。
    pub(crate) fn encode_v1_json(&self) -> Result<String, String> {
        let mut market_members = Vec::with_capacity(self.markets.len());
        for (instrument_id, fills) in &self.markets {
            let fills_object = parse_object(&fills.encode_v1_json()?)
                .map_err(|error| format!("encoded lane fills JSON decode failed: {error}"))?;
            market_members.push(JsonValue::Object(JsonObject {
                members: vec![
                    (
                        "instrument_id".to_owned(),
                        JsonValue::String(instrument_id.clone()),
                    ),
                    ("fills".to_owned(), JsonValue::Object(fills_object)),
                ],
            }));
        }
        let root = JsonObject {
            members: vec![
                ("schema_version".to_owned(), JsonValue::Integer(1)),
                (
                    "canonical_encoding_version".to_owned(),
                    JsonValue::Integer(1),
                ),
                (
                    "primary_instrument_id".to_owned(),
                    JsonValue::String(self.base.primary_instrument_id().to_owned()),
                ),
                ("markets".to_owned(), JsonValue::Array(market_members)),
                (
                    "portfolio_hash".to_owned(),
                    JsonValue::String(self.state_hash.clone()),
                ),
            ],
        };
        Ok(JsonValue::Object(root).to_json_text())
    }
}

/// 解码一段已展开事务引用、已恢复差值历史且编码版本归一为 1 的旧 fill 快照对象。
pub(crate) fn decode_legacy_fill_snapshot_object(
    mut object: JsonObject,
) -> Result<LegacyFillSnapshotV1, String> {
    exact_keys(&object, ROOT_KEYS)?;
    if required_i64(&object, "schema_version")? != 1 {
        return Err("fill snapshot schema_version mismatch".to_owned());
    }
    if required_i64(&object, "canonical_encoding_version")? != 1 {
        return Err(
            "fill snapshot canonical_encoding_version must be 1 before decoding".to_owned(),
        );
    }
    let stored_state_hash = required_string(&object, "state_hash")?.to_owned();
    let mut contexts = Vec::new();
    let mut has_context = false;
    {
        let markets = required_array_mut(&mut object, "market_history")?;
        contexts
            .try_reserve_exact(markets.len())
            .map_err(|_| "participant context list allocation failed".to_owned())?;
        for (index, value) in markets.iter_mut().enumerate() {
            let market = value
                .as_object_mut()
                .ok_or_else(|| format!("market_history[{index}] must be an object"))?;
            let context = if market.contains_key("participant_context_payload") {
                exact_keys(market, MARKET_PARTICIPANT_KEYS)?;
                let payload = required_string(market, "participant_context_payload")?;
                let decoded =
                    decode_legacy_participant_market_context(payload).map_err(|error| {
                        format!("market_history[{index}] participant context invalid: {error}")
                    })?;
                market.remove("participant_context_payload");
                has_context = true;
                Some(decoded)
            } else {
                exact_keys(market, MARKET_KEYS)?;
                None
            };
            contexts.push(context);
        }
    }

    if !has_context {
        let snapshot = decode_runtime_fill_snapshot(&JsonValue::Object(object).to_json_text())
            .map_err(|error| format!("fill snapshot business decoding failed: {error}"))?;
        return LegacyFillSnapshotV1::from_parts_unchecked(
            snapshot.clone(),
            vec![None; snapshot.market_history().len()],
            snapshot.state_hash().to_owned(),
        );
    }

    let policy_object = required_object(&object, "impact_policy")?.clone();
    let policy = decode_policy_from_object(&policy_object.to_json_text())?;
    let state_values = required_array(&object, "market_history")?;
    let mut states = Vec::new();
    states
        .try_reserve_exact(state_values.len())
        .map_err(|_| "market state list allocation failed".to_owned())?;
    for (index, value) in state_values.iter().enumerate() {
        let state_object = value
            .as_object()
            .ok_or_else(|| format!("market_history[{index}] must be an object"))?;
        states.push(decode_base_market_state(state_object).map_err(|error| {
            format!("market_history[{index}] base market state invalid: {error}")
        })?);
    }
    let record_values = required_array(&object, "journal_records")?;
    let base_hash = compute_base_snapshot_hash_for_decode(&states, &policy, record_values)?;
    replace_string(&mut object, "state_hash", &base_hash)?;
    let base = decode_runtime_fill_snapshot(&JsonValue::Object(object).to_json_text())
        .map_err(|error| format!("fill snapshot business decoding failed: {error}"))?;
    if base.state_hash() != base_hash {
        return Err("base fill snapshot hash verification failed".to_owned());
    }

    for (index, context) in contexts.iter().enumerate() {
        if let Some(context) = context {
            validate_context_binding(
                context,
                &base.market_history()[index],
                &format!("market_history[{index}]"),
            )?;
        }
    }
    validate_context_transitions(&base, &contexts)?;
    let legacy_hash = compute_context_aware_snapshot_hash(&base, &contexts)?;
    if stored_state_hash != legacy_hash {
        return Err("fill snapshot state_hash mismatch".to_owned());
    }
    LegacyFillSnapshotV1::from_parts_unchecked(base, contexts, stored_state_hash)
}

/// 解码 sealed 分区的单个市场状态对象并同时保留可选参与者上下文。
pub(crate) fn decode_legacy_market_state_object(
    object: &JsonObject,
    policy_source: &RuntimeFillSnapshotV1,
    path: &str,
) -> Result<
    (
        RuntimeFillSnapshotV1,
        Option<LegacyParticipantMarketContextV1>,
    ),
    String,
> {
    let mut stripped = object.clone();
    let context = if stripped.contains_key("participant_context_payload") {
        exact_keys(&stripped, MARKET_PARTICIPANT_KEYS)?;
        let payload = required_string(&stripped, "participant_context_payload")?;
        let decoded = decode_legacy_participant_market_context(payload)
            .map_err(|error| format!("{path} participant context invalid: {error}"))?;
        stripped.remove("participant_context_payload");
        Some(decoded)
    } else {
        exact_keys(&stripped, MARKET_KEYS)?;
        None
    };
    let source = JsonValue::Object(stripped).to_json_text();
    let snapshot = RuntimeFillSnapshotV1::from_market_state_json(&source, policy_source)
        .map_err(|error| format!("{path} invalid: {error}"))?;
    if let Some(context) = context.as_ref() {
        validate_context_binding(context, &snapshot.market_history()[0], path)?;
    }
    Ok((snapshot, context))
}

/// 把单个基础市场状态对象规范编码为带可选旧上下文的 JSON。
pub(crate) fn encode_legacy_market_state_object(
    state_snapshot: &RuntimeFillSnapshotV1,
    context: Option<&LegacyParticipantMarketContextV1>,
) -> Result<String, String> {
    let encoded = state_snapshot
        .single_market_state_json()
        .map_err(|error| error.to_string())?;
    let Some(context) = context else {
        return Ok(encoded);
    };
    let mut object = parse_object(&encoded)
        .map_err(|error| format!("encoded market state JSON decode failed: {error}"))?;
    object.members.push((
        "participant_context_payload".to_owned(),
        JsonValue::String(context.canonical_payload().to_owned()),
    ));
    Ok(JsonValue::Object(object).to_json_text())
}

/// 重算旧快照的上下文感知状态哈希。
pub(crate) fn compute_context_aware_snapshot_hash(
    snapshot: &RuntimeFillSnapshotV1,
    contexts: &[Option<LegacyParticipantMarketContextV1>],
) -> Result<String, String> {
    if contexts.len() != snapshot.market_history().len() {
        return Err("participant context map length differs from market history".to_owned());
    }
    let mut writer = CanonicalWriter::new(SNAPSHOT_HASH_DOMAIN)
        .map_err(|error| format!("snapshot hash writer failed: {error}"))?;
    RuntimeFillSnapshotV1::append_policy_fields(&mut writer, snapshot)
        .map_err(|error| error.to_string())?;
    canonical_text(&mut writer, &snapshot.market_history().len().to_string())?;
    for (index, context) in contexts.iter().enumerate() {
        RuntimeFillSnapshotV1::append_market_state_fields(&mut writer, snapshot, index)
            .map_err(|error| error.to_string())?;
        if let Some(context) = context {
            canonical_text(&mut writer, context.context_hash())?;
        }
    }
    canonical_text(&mut writer, &snapshot.records().len().to_string())?;
    for record in snapshot.records() {
        RuntimeFillSnapshotV1::append_record_fields(&mut writer, record)
            .map_err(|error| error.to_string())?;
    }
    Ok(writer.finish_hex())
}

/// 校验一段旧 fill 快照的上下文绑定、同日连续性与所有字段闭包。
pub(crate) fn validate_context_chain(
    snapshot: &RuntimeFillSnapshotV1,
    contexts: &[Option<LegacyParticipantMarketContextV1>],
) -> Result<(), String> {
    if contexts.len() != snapshot.market_history().len() {
        return Err("participant context map length differs from market history".to_owned());
    }
    for (index, context) in contexts.iter().enumerate() {
        if let Some(context) = context {
            validate_context_binding(
                context,
                &snapshot.market_history()[index],
                &format!("market_history[{index}]"),
            )?;
        }
    }
    validate_context_transitions(snapshot, contexts)
}

fn validate_context_binding(
    context: &LegacyParticipantMarketContextV1,
    state: &FillStagedCommitMarketStateV1,
    path: &str,
) -> Result<(), String> {
    let snapshot = state.snapshot();
    let open = context.open_input();
    if open.input_id != snapshot.participant_open_input_id()
        || open.input_hash != snapshot.participant_open_input_hash()
        || open.instrument_id != snapshot.instrument_id()
        || open.generation_id != snapshot.generation_id()
        || open.day_id != snapshot.day_id()
    {
        return Err(format!(
            "{path} participant context does not match the liquidity snapshot"
        ));
    }
    Ok(())
}

fn validate_context_transitions(
    snapshot: &RuntimeFillSnapshotV1,
    contexts: &[Option<LegacyParticipantMarketContextV1>],
) -> Result<(), String> {
    for index in 0..snapshot.market_history().len().saturating_sub(1) {
        let before = &snapshot.market_history()[index];
        let after = &snapshot.market_history()[index.saturating_add(1)];
        if before.snapshot().day_id() == after.snapshot().day_id()
            && contexts[index] != contexts[index.saturating_add(1)]
        {
            return Err(format!(
                "market_history[{index}] same-day transition changes participant context"
            ));
        }
    }
    Ok(())
}

fn compute_legacy_portfolio_hash(
    primary_instrument_id: &str,
    base: &sxb_application::RuntimeFillPortfolioSnapshotV1,
    markets: &BTreeMap<String, LegacyFillSnapshotV1>,
) -> Result<String, String> {
    let mut writer = CanonicalWriter::new(PORTFOLIO_HASH_DOMAIN)
        .map_err(|error| format!("portfolio hash writer failed: {error}"))?;
    canonical_text(&mut writer, primary_instrument_id)?;
    canonical_text(&mut writer, base.impact_transition_policy().policy_hash())?;
    canonical_text(&mut writer, &markets.len().to_string())?;
    for (instrument_id, fills) in markets {
        canonical_text(&mut writer, instrument_id)?;
        canonical_text(&mut writer, fills.state_hash())?;
    }
    Ok(writer.finish_hex())
}

fn inject_participant_contexts(
    object: &mut JsonObject,
    contexts: &[Option<LegacyParticipantMarketContextV1>],
) -> Result<(), String> {
    let markets = required_array_mut(object, "market_history")?;
    if markets.len() != contexts.len() {
        return Err("participant context map length differs from market history".to_owned());
    }
    for (market, context) in markets.iter_mut().zip(contexts) {
        let Some(context) = context else {
            continue;
        };
        let object = market
            .as_object_mut()
            .ok_or_else(|| "market_history entry must be an object".to_owned())?;
        object.members.push((
            "participant_context_payload".to_owned(),
            JsonValue::String(context.canonical_payload().to_owned()),
        ));
    }
    Ok(())
}

fn replace_string(object: &mut JsonObject, key: &str, value: &str) -> Result<(), String> {
    let Some((_, existing)) = object
        .members
        .iter_mut()
        .find(|(existing_key, _)| existing_key == key)
    else {
        return Err(format!("missing string field {key}"));
    };
    *existing = JsonValue::String(value.to_owned());
    Ok(())
}

fn canonical_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), String> {
    writer
        .text(value)
        .map_err(|error| format!("canonical text encoding failed: {error}"))
}

fn compute_base_snapshot_hash_for_decode(
    states: &[FillStagedCommitMarketStateV1],
    policy: &FillImpactTransitionPolicyV1,
    records: &[JsonValue],
) -> Result<String, String> {
    if states.is_empty() {
        return Err("market_history must not be empty".to_owned());
    }
    let mut writer = CanonicalWriter::new(SNAPSHOT_HASH_DOMAIN)
        .map_err(|error| format!("snapshot hash writer failed: {error}"))?;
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
        canonical_text(&mut writer, &value)?;
    }
    canonical_text(&mut writer, &states.len().to_string())?;
    for state in states {
        append_market_state_hash_fields(&mut writer, state)?;
    }
    canonical_text(&mut writer, &records.len().to_string())?;
    for record in records {
        append_raw_record_hash(&mut writer, record, states)?;
    }
    Ok(writer.finish_hex())
}

fn append_market_state_hash_fields(
    writer: &mut CanonicalWriter,
    state: &FillStagedCommitMarketStateV1,
) -> Result<(), String> {
    for value in [
        state.snapshot().snapshot_hash().to_owned(),
        state.day_state().liquidity_day_state_hash().to_owned(),
        state.impact_state().impact_state_hash().to_owned(),
        state.instrument_status().persisted_name().to_owned(),
        state.availability().persisted_name().to_owned(),
        state.executable_price().raw().to_string(),
    ] {
        canonical_text(writer, &value)?;
    }
    Ok(())
}

fn append_raw_record_hash(
    writer: &mut CanonicalWriter,
    value: &JsonValue,
    states: &[FillStagedCommitMarketStateV1],
) -> Result<(), String> {
    let record = value
        .as_object()
        .ok_or_else(|| "journal record must be an object".to_owned())?;
    let before_index = usize::try_from(field_i64(record, "before_market_index")?)
        .map_err(|_| "before_market_index is invalid".to_owned())?;
    let after_index = usize::try_from(field_i64(record, "after_market_index")?)
        .map_err(|_| "after_market_index is invalid".to_owned())?;
    let before = states
        .get(before_index)
        .ok_or_else(|| "before_market_index is outside history".to_owned())?;
    let after = states
        .get(after_index)
        .ok_or_else(|| "after_market_index is outside history".to_owned())?;
    let impact_policy = field_object(record, "impact_policy")?;
    for text in [
        field_str(record, "fill_id")?,
        field_str(record, "account_id")?,
        field_str(record, "generation_id")?,
        field_str(impact_policy, "policy_hash")?,
        field_str(record, "ledger_staging_token_id")?,
        field_i64(record, "fee_minor_units")?.to_string().as_str(),
        before.snapshot().snapshot_hash(),
        after.snapshot().snapshot_hash(),
    ] {
        canonical_text(writer, text)?;
    }
    append_raw_intent(writer, field_object(record, "intent")?)?;
    append_raw_proposal(writer, field_object(record, "proposal")?)?;
    append_raw_remainder(writer, field_value(record, "remainder_instruction")?)?;
    append_raw_journal(writer, field_object(record, "journal")?)?;
    append_raw_attribution(writer, field_object(record, "attribution")?)?;
    append_raw_transaction(writer, field_object(record, "transaction")?)?;
    append_raw_stage3(writer, field_value(record, "stage3_evidence")?)?;
    Ok(())
}

fn append_raw_intent(writer: &mut CanonicalWriter, value: &JsonObject) -> Result<(), String> {
    for text in [
        field_str(value, "intent_id")?,
        field_str(value, "client_request_id")?,
        field_str(value, "generation_id")?,
        field_str(value, "instrument_id")?,
        field_str(value, "side")?,
        field_i64(value, "quantity_units")?.to_string().as_str(),
        field_str(value, "order_type")?,
        field_str(value, "fill_policy")?,
    ] {
        canonical_text(writer, text)?;
    }
    append_optional_i64_field(writer, value, "limit_price_raw")?;
    append_optional_i64_field(writer, value, "trigger_price_raw")?;
    append_optional_i64_field(writer, value, "protection_bps")?;
    for text in [
        field_str(value, "sort_risk_priority")?,
        field_i64(value, "sort_price_priority_raw")?
            .to_string()
            .as_str(),
        field_i64(value, "sort_created_moment")?
            .to_string()
            .as_str(),
        field_i64(value, "sort_sequence_no")?.to_string().as_str(),
        field_str(value, "sort_order_id")?,
    ] {
        canonical_text(writer, text)?;
    }
    Ok(())
}

fn append_raw_proposal(writer: &mut CanonicalWriter, value: &JsonObject) -> Result<(), String> {
    for text in [
        field_str(value, "proposal_id")?,
        field_str(value, "intent_id")?,
        field_str(value, "generation_id")?,
        field_i64(value, "tick")?.to_string().as_str(),
        field_i64(value, "executable_quantity_units")?
            .to_string()
            .as_str(),
        field_i64(value, "reference_price_raw")?
            .to_string()
            .as_str(),
        field_i64(value, "fill_price_raw")?.to_string().as_str(),
        field_i64(value, "temporary_impact_bps")?
            .to_string()
            .as_str(),
        field_i64(value, "requested_permanent_impact_bps")?
            .to_string()
            .as_str(),
        field_i64(value, "realized_permanent_impact_bps")?
            .to_string()
            .as_str(),
    ] {
        canonical_text(writer, text)?;
    }
    append_optional_text_field(writer, value, "remainder_instruction_id")?;
    canonical_text(
        writer,
        field_str(value, "participant_liquidity_input_hash")?,
    )?;
    canonical_text(writer, field_str(value, "market_base_snapshot_hash")?)
}

fn append_raw_remainder(writer: &mut CanonicalWriter, value: &JsonValue) -> Result<(), String> {
    match value {
        JsonValue::Null => canonical_text(writer, "0"),
        JsonValue::Object(remainder) => {
            canonical_text(writer, "1")?;
            for text in [
                field_str(remainder, "remainder_instruction_id")?,
                field_str(remainder, "intent_id")?,
                field_i64(remainder, "remaining_quantity_units")?
                    .to_string()
                    .as_str(),
                field_str(remainder, "action")?,
                field_str(remainder, "reason_code")?,
            ] {
                canonical_text(writer, text)?;
            }
            Ok(())
        }
        _ => Err("remainder_instruction must be null or an object".to_owned()),
    }
}

fn append_raw_journal(writer: &mut CanonicalWriter, value: &JsonObject) -> Result<(), String> {
    for text in [
        field_str(value, "journal_idempotency_key")?,
        field_str(value, "fill_id")?,
        field_str(value, "generation_id")?,
        field_str(value, "participant_liquidity_input_hash")?,
        field_str(value, "market_base_snapshot_hash")?,
        field_str(value, "ledger_transaction_id")?,
        field_i64(value, "expected_ledger_version")?
            .to_string()
            .as_str(),
        field_str(value, "participant_impact_record_id")?,
        field_str(value, "proposal_id")?,
    ] {
        canonical_text(writer, text)?;
    }
    append_optional_text_field(writer, value, "remainder_instruction_id")?;
    for text in [
        field_i64(value, "fill_quantity_units")?
            .to_string()
            .as_str(),
        field_i64(value, "fill_price_raw")?.to_string().as_str(),
        field_str(value, "snapshot_before_hash")?,
        field_str(value, "snapshot_after_hash")?,
        field_str(value, "day_state_before_hash")?,
        field_str(value, "day_state_after_hash")?,
        field_str(value, "impact_state_before_hash")?,
        field_str(value, "impact_state_after_hash")?,
        field_str(value, "impact_transition_policy_hash")?,
    ] {
        canonical_text(writer, text)?;
    }
    append_optional_text_field(writer, value, "stage3_evidence_hash")
}

fn append_raw_attribution(writer: &mut CanonicalWriter, value: &JsonObject) -> Result<(), String> {
    for text in [
        field_str(value, "participant_impact_record_id")?,
        field_str(value, "fill_id")?,
        field_str(value, "generation_id")?,
        field_str(value, "instrument_id")?,
        field_i64(value, "tick")?.to_string().as_str(),
        field_i64(value, "day_id")?.to_string().as_str(),
        field_str(value, "participant_liquidity_input_hash")?,
        field_str(value, "market_base_snapshot_hash")?,
        field_i64(value, "fill_quantity_units")?
            .to_string()
            .as_str(),
        field_i64(value, "fill_price_raw")?.to_string().as_str(),
        field_i64(value, "tick_consumed_before_units")?
            .to_string()
            .as_str(),
        field_i64(value, "tick_consumed_after_units")?
            .to_string()
            .as_str(),
        field_i64(value, "day_consumed_before_units")?
            .to_string()
            .as_str(),
        field_i64(value, "day_consumed_after_units")?
            .to_string()
            .as_str(),
        field_i64(value, "permanent_impact_before_bps")?
            .to_string()
            .as_str(),
        field_i64(value, "permanent_impact_after_bps")?
            .to_string()
            .as_str(),
        field_i64(value, "inventory_pressure_before_bps")?
            .to_string()
            .as_str(),
        field_i64(value, "inventory_pressure_after_bps")?
            .to_string()
            .as_str(),
        field_str(value, "snapshot_before_hash")?,
        field_str(value, "snapshot_after_hash")?,
        field_str(value, "day_state_before_hash")?,
        field_str(value, "day_state_after_hash")?,
        field_str(value, "impact_state_before_hash")?,
        field_str(value, "impact_state_after_hash")?,
        field_str(value, "ledger_transaction_id")?,
    ] {
        canonical_text(writer, text)?;
    }
    Ok(())
}

fn append_raw_transaction(writer: &mut CanonicalWriter, value: &JsonObject) -> Result<(), String> {
    for text in [
        field_str(value, "transaction_id")?,
        field_str(value, "account_id")?,
        field_str(value, "idempotency_key")?,
        field_i64(value, "tick")?.to_string().as_str(),
        field_str(value, "kind")?,
        field_str(value, "status")?,
    ] {
        canonical_text(writer, text)?;
    }
    append_optional_text_field(writer, value, "source_event_id")?;
    append_optional_text_field(writer, value, "source_business_key")?;
    append_optional_text_field(writer, value, "termination_batch_identity_hash")?;
    append_settlement_cashflow_version(writer, value, "settlement_cashflow_version")?;
    let postings = required_array(value, "postings")?;
    canonical_text(writer, &postings.len().to_string())?;
    for posting in postings {
        let posting = posting
            .as_object()
            .ok_or_else(|| "transaction posting must be an object".to_owned())?;
        canonical_text(writer, field_str(posting, "account_code")?)?;
        canonical_text(
            writer,
            field_i64(posting, "debit_minor_units")?
                .to_string()
                .as_str(),
        )?;
        canonical_text(
            writer,
            field_i64(posting, "credit_minor_units")?
                .to_string()
                .as_str(),
        )?;
        append_optional_text_field(writer, posting, "instrument_id")?;
        append_optional_i64_field(writer, posting, "quantity_units")?;
        append_optional_text_field(writer, posting, "termination_batch_identity_hash")?;
        append_settlement_cashflow_version(writer, posting, "settlement_cashflow_version")?;
        append_optional_text_field(writer, posting, "memo_key")?;
    }
    Ok(())
}

fn append_raw_stage3(writer: &mut CanonicalWriter, value: &JsonValue) -> Result<(), String> {
    if matches!(value, JsonValue::Null) {
        return canonical_text(writer, "0");
    }
    let dto: Stage3Dto = serde_json::from_str(&value.to_json_text())
        .map_err(|error| format!("stage3 evidence JSON decoding failed: {error}"))?;
    let evidence = stage3_from_dto(dto)?;
    canonical_text(writer, "1")?;
    for text in [
        evidence.account_id().to_owned(),
        evidence.committed_lot_version().to_string(),
        evidence.committed_lot_payload_hash().to_owned(),
        evidence.instrument_id().to_owned(),
        evidence.carrying_amount().minor_units().to_string(),
        evidence.evidence_hash().to_owned(),
    ] {
        canonical_text(writer, &text)?;
    }
    append_raw_lots(writer, evidence.committed_lots())?;
    append_raw_lots(writer, evidence.consumed_lots())
}

fn append_raw_lots(writer: &mut CanonicalWriter, lots: &[PositionLotV1]) -> Result<(), String> {
    canonical_text(writer, &lots.len().to_string())?;
    for lot in lots {
        for text in [
            lot.lot_id().to_owned(),
            lot.instrument_id().to_owned(),
            lot.signed_quantity().to_string(),
            lot.opened_tick().to_string(),
            lot.cost_per_unit().minor_units().to_string(),
            lot.source_fill_id().to_owned(),
        ] {
            canonical_text(writer, &text)?;
        }
    }
    Ok(())
}

fn append_optional_text_field(
    writer: &mut CanonicalWriter,
    object: &JsonObject,
    key: &str,
) -> Result<(), String> {
    match field_value(object, key)? {
        JsonValue::Null => canonical_text(writer, "0"),
        JsonValue::String(value) => {
            canonical_text(writer, "1")?;
            canonical_text(writer, value)
        }
        _ => Err(format!("{key} must be null or a string")),
    }
}

fn append_optional_i64_field(
    writer: &mut CanonicalWriter,
    object: &JsonObject,
    key: &str,
) -> Result<(), String> {
    match field_value(object, key)? {
        JsonValue::Null => canonical_text(writer, "0"),
        JsonValue::Integer(value) => {
            canonical_text(writer, "1")?;
            canonical_text(writer, &value.to_string())
        }
        _ => Err(format!("{key} must be null or an integer")),
    }
}

fn append_settlement_cashflow_version(
    writer: &mut CanonicalWriter,
    object: &JsonObject,
    key: &str,
) -> Result<(), String> {
    match field_value(object, key)? {
        JsonValue::Null => canonical_text(writer, "0"),
        JsonValue::Integer(value) => canonical_text(writer, &value.to_string()),
        _ => Err(format!("{key} must be null or an integer")),
    }
}

fn field_value<'a>(object: &'a JsonObject, key: &str) -> Result<&'a JsonValue, String> {
    object
        .get(key)
        .ok_or_else(|| format!("missing field {key}"))
}

fn field_object<'a>(object: &'a JsonObject, key: &str) -> Result<&'a JsonObject, String> {
    field_value(object, key)?
        .as_object()
        .ok_or_else(|| format!("{key} must be an object"))
}

fn field_str<'a>(object: &'a JsonObject, key: &str) -> Result<&'a str, String> {
    field_value(object, key)?
        .as_str()
        .ok_or_else(|| format!("{key} must be a string"))
}

fn field_i64(object: &JsonObject, key: &str) -> Result<i64, String> {
    field_value(object, key)?
        .as_i64()
        .ok_or_else(|| format!("{key} must be an integer"))
}

fn decode_policy_from_object(value: &str) -> Result<FillImpactTransitionPolicyV1, String> {
    let dto: PolicyDto = serde_json::from_str(value)
        .map_err(|error| format!("impact policy JSON decoding failed: {error}"))?;
    FillImpactTransitionPolicyV1::with_declared_hash(
        RatePpm::from_unit_interval(dto.pressure_retention_ppm)
            .map_err(|error| format!("pressure_retention_ppm invalid: {error}"))?,
        RateBps::from_minor_units(dto.pressure_per_turnover_bps)
            .map_err(|error| format!("pressure_per_turnover_bps invalid: {error}"))?,
        RateBps::from_minor_units(dto.player_pressure_cap_bps)
            .map_err(|error| format!("player_pressure_cap_bps invalid: {error}"))?,
        RateBps::from_minor_units(dto.regime_pressure_target_bps)
            .map_err(|error| format!("regime_pressure_target_bps invalid: {error}"))?,
        dto.math_algorithm_version,
        dto.policy_hash,
    )
    .map_err(|error| format!("impact policy invalid: {error}"))
}

fn decode_base_market_state(value: &JsonObject) -> Result<FillStagedCommitMarketStateV1, String> {
    let dto: MarketStateDto = serde_json::from_str(&value.to_json_text())
        .map_err(|error| format!("market state JSON decoding failed: {error}"))?;
    FillStagedCommitMarketStateV1::with_execution(
        snapshot_from_dto(dto.snapshot)?,
        day_state_from_dto(dto.day_state)?,
        impact_state_from_dto(dto.impact_state)?,
        InstrumentStatus::from_persisted_name(&dto.instrument_status)
            .ok_or_else(|| "instrument_status is invalid".to_owned())?,
        InstrumentAvailability::from_persisted_name(&dto.availability)
            .ok_or_else(|| "availability is invalid".to_owned())?,
        Price::from_raw(dto.executable_price_raw)
            .map_err(|error| format!("executable_price_raw invalid: {error}"))?,
    )
    .map_err(|error| format!("market state invalid: {error}"))
}

fn snapshot_from_dto(value: SnapshotStateDto) -> Result<LiquiditySnapshot, String> {
    LiquiditySnapshot::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id,
        value.tick,
        value.day_id,
        value.generation_id,
        Price::from_raw(value.clean_mark_raw)
            .map_err(|error| format!("clean_mark_raw invalid: {error}"))?,
        Price::from_raw(value.bid_raw).map_err(|error| format!("bid_raw invalid: {error}"))?,
        Price::from_raw(value.ask_raw).map_err(|error| format!("ask_raw invalid: {error}"))?,
        RateBps::from_minor_units(value.spread_bps)
            .map_err(|error| format!("spread_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.effective_spread_bps)
            .map_err(|error| format!("effective_spread_bps invalid: {error}"))?,
        Quantity::from_units(value.lot_size_units)
            .map_err(|error| format!("lot_size_units invalid: {error}"))?,
        Quantity::from_units(value.base_volume_at_open_units)
            .map_err(|error| format!("base_volume_at_open_units invalid: {error}"))?,
        Quantity::from_units(value.tick_budget_units)
            .map_err(|error| format!("tick_budget_units invalid: {error}"))?,
        Quantity::from_units(value.daily_player_budget_units)
            .map_err(|error| format!("daily_player_budget_units invalid: {error}"))?,
        Quantity::from_units(value.daily_player_consumed_units)
            .map_err(|error| format!("daily_player_consumed_units invalid: {error}"))?,
        RateBps::from_minor_units(value.permanent_impact_bps)
            .map_err(|error| format!("permanent_impact_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.temporary_impact_cap_bps)
            .map_err(|error| format!("temporary_impact_cap_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.permanent_impact_cap_bps)
            .map_err(|error| format!("permanent_impact_cap_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.inventory_pressure_bps)
            .map_err(|error| format!("inventory_pressure_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.inventory_pressure_cap_bps)
            .map_err(|error| format!("inventory_pressure_cap_bps invalid: {error}"))?,
        value.impact_state_version,
        value.impact_state_hash,
        value.liquidity_policy_version,
        value.liquidity_policy_hash,
        value.market_base_snapshot_hash,
        value.participant_open_input_id,
        value.participant_open_input_hash,
        value.participant_liquidity_input_id,
        value.participant_liquidity_input_hash,
        value.state_version,
    )
    .map_err(|error| format!("liquidity snapshot invalid: {error}"))
}

fn day_state_from_dto(value: DayStateDto) -> Result<LiquidityDayState, String> {
    LiquidityDayState::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id,
        value.day_id,
        value.generation_id,
        value.liquidity_policy_version,
        value.liquidity_policy_hash,
        value.participant_open_input_id,
        value.participant_open_input_hash,
        Quantity::from_units(value.base_volume_at_open_units)
            .map_err(|error| format!("base_volume_at_open_units invalid: {error}"))?,
        value.ticks_per_day,
        value.tick_allocation_policy_version,
        value.tick_allocation_policy_hash,
        quantity_list(&value.tick_cumulative_budget_units)?,
        quantity_list(&value.tick_budget_units)?,
        value.tick_allocation_curve_hash,
        RatePpm::from_unit_interval(value.effective_player_participation_ppm)
            .map_err(|error| format!("participation ppm invalid: {error}"))?,
        Quantity::from_units(value.daily_player_budget_units)
            .map_err(|error| format!("daily_player_budget_units invalid: {error}"))?,
        Quantity::from_units(value.daily_player_consumed_units)
            .map_err(|error| format!("daily_player_consumed_units invalid: {error}"))?,
        quantity_list(&value.tick_consumed_units)?,
        value.tick_cursor,
        value.last_committed_fill_seq,
        value.state_version,
    )
    .map_err(|error| format!("liquidity day-state invalid: {error}"))
}

fn impact_state_from_dto(value: ImpactStateDto) -> Result<ImpactState, String> {
    ImpactState::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id,
        RateBps::from_minor_units(value.permanent_impact_bps)
            .map_err(|error| format!("permanent_impact_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.permanent_impact_cap_bps)
            .map_err(|error| format!("permanent_impact_cap_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.inventory_pressure_bps)
            .map_err(|error| format!("inventory_pressure_bps invalid: {error}"))?,
        RateBps::from_minor_units(value.inventory_pressure_cap_bps)
            .map_err(|error| format!("inventory_pressure_cap_bps invalid: {error}"))?,
        value.last_pressure_input_hash,
        value.last_pressure_fill_id,
        value.last_decay_tick,
        value.last_fill_seq,
        value.math_algorithm_version,
        value.state_version,
    )
    .map_err(|error| format!("impact state invalid: {error}"))
}

fn stage3_from_dto(value: Stage3Dto) -> Result<FillStagedCommitStage3EvidenceV1, String> {
    FillStagedCommitStage3EvidenceV1::new(
        value.account_id,
        value.committed_lot_version,
        value.committed_lot_payload_hash,
        value
            .committed_lots
            .into_iter()
            .map(lot_from_dto)
            .collect::<Result<Vec<_>, _>>()?,
        value
            .consumed_lots
            .into_iter()
            .map(lot_from_dto)
            .collect::<Result<Vec<_>, _>>()?,
        Money::from_minor_units(value.carrying_amount_minor_units),
        value.instrument_id,
    )
    .map_err(|error| format!("stage3 evidence invalid: {error}"))
}

fn lot_from_dto(value: LotDto) -> Result<PositionLotV1, String> {
    PositionLotV1::new(
        value.lot_id,
        value.instrument_id,
        value.signed_quantity,
        value.opened_tick,
        Money::from_minor_units(value.cost_per_unit_minor_units),
        value.source_fill_id,
    )
    .map_err(|error| format!("position lot invalid: {error}"))
}

fn quantity_list(values: &[i64]) -> Result<Vec<Quantity>, String> {
    values
        .iter()
        .map(|value| {
            Quantity::from_units(*value).map_err(|error| format!("quantity list invalid: {error}"))
        })
        .collect()
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PolicyDto {
    pressure_retention_ppm: i64,
    pressure_per_turnover_bps: i64,
    player_pressure_cap_bps: i64,
    regime_pressure_target_bps: i64,
    math_algorithm_version: String,
    policy_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct MarketStateDto {
    snapshot: SnapshotStateDto,
    day_state: DayStateDto,
    impact_state: ImpactStateDto,
    instrument_status: String,
    availability: String,
    executable_price_raw: i64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct SnapshotStateDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    generation_id: String,
    clean_mark_raw: i64,
    bid_raw: i64,
    ask_raw: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    lot_size_units: i64,
    base_volume_at_open_units: i64,
    tick_budget_units: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    permanent_impact_bps: i64,
    temporary_impact_cap_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    impact_state_version: u64,
    impact_state_hash: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    market_base_snapshot_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    state_version: u64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct DayStateDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    day_id: u64,
    generation_id: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    base_volume_at_open_units: i64,
    ticks_per_day: u32,
    tick_allocation_policy_version: u64,
    tick_allocation_policy_hash: String,
    tick_cumulative_budget_units: Vec<i64>,
    tick_budget_units: Vec<i64>,
    tick_allocation_curve_hash: String,
    effective_player_participation_ppm: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    tick_consumed_units: Vec<i64>,
    tick_cursor: u64,
    last_committed_fill_seq: u64,
    state_version: u64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ImpactStateDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    permanent_impact_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    last_pressure_input_hash: Option<String>,
    last_pressure_fill_id: Option<String>,
    last_decay_tick: u64,
    last_fill_seq: u64,
    math_algorithm_version: String,
    state_version: u64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Stage3Dto {
    account_id: String,
    committed_lot_version: u64,
    committed_lot_payload_hash: String,
    committed_lots: Vec<LotDto>,
    consumed_lots: Vec<LotDto>,
    carrying_amount_minor_units: i64,
    instrument_id: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct LotDto {
    lot_id: String,
    instrument_id: String,
    signed_quantity: u64,
    opened_tick: u64,
    cost_per_unit_minor_units: i64,
    source_fill_id: String,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::encoding::hash_text;
    use crate::legacy_accounts_codec::extract_accounts_ledger;
    use crate::legacy_json::expand_transaction_references;
    use crate::legacy_market_codec::{decode_market, DecodedMarket};
    use crate::legacy_participant_context::{
        test_fixture_context_from_open, test_fixture_context_with_added_signal,
        test_fixture_policy_state,
    };
    use crate::legacy_sealed_market_codec::{
        decode_sealed_market_portfolio_v1, empty_removed_prefix_digest, encode_portfolio,
        LegacySealedHistoryArchiveV1, LegacySealedMarketLaneV1, LegacySealedMarketPortfolioV1,
        CURRENT_SEALED_SCHEMA_VERSION,
    };
    use flate2::write::DeflateEncoder;
    use flate2::Compression;
    use std::io::Write as _;
    use sxb_application::FillStagedCommitRecordV1;
    use sxb_ledger::{
        AccountCode, LedgerPosting, LedgerSnapshot, LedgerStatus, LedgerTransaction,
        LedgerTransactionKind,
    };
    use sxb_market::{
        DataQuality, FillImpactTransitionPolicyV1, FillJournalEntryV1,
        FillParticipantImpactRecordV1, ImpactState, InstrumentAvailability, InstrumentStatus,
        ParticipantOpenInput,
    };
    use sxb_orders::{
        ExecutionIntentV1, FillProposalV1, OrderFillPolicy, OrderRiskPriority, OrderSide,
        OrderSortKeyV1, OrderType,
    };
    use sxb_types::GenerationId;

    struct FillFixture {
        context: Option<LegacyParticipantMarketContextV1>,
        base: RuntimeFillSnapshotV1,
        legacy: LegacyFillSnapshotV1,
        policy: FillImpactTransitionPolicyV1,
    }

    fn build_fill_fixture(
        instrument_id: &str,
        include_context: bool,
    ) -> Result<FillFixture, String> {
        let (flow_policy, flow_state) = test_fixture_policy_state(instrument_id, 1, "0000000001")?;
        let open = build_open_input(instrument_id, 1, &flow_policy, &flow_state)?;
        let context = test_fixture_context_from_open(open.clone(), flow_policy, flow_state)?;
        let fill_policy = build_fill_policy()?;
        let state = build_market_state(
            instrument_id,
            &open,
            0,
            1,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let base = RuntimeFillSnapshotV1::new(vec![state], vec![], fill_policy.clone())
            .map_err(|error| error.to_string())?;
        let (contexts, legacy_hash) = if include_context {
            let contexts = vec![Some(context.clone())];
            let legacy_hash = compute_context_aware_snapshot_hash(&base, &contexts)?;
            (contexts, legacy_hash)
        } else {
            (vec![None], base.state_hash().to_owned())
        };
        let legacy =
            LegacyFillSnapshotV1::from_verified_parts(base.clone(), contexts, legacy_hash)?;
        Ok(FillFixture {
            context: include_context.then_some(context),
            base,
            legacy,
            policy: fill_policy,
        })
    }

    fn build_fill_policy() -> Result<FillImpactTransitionPolicyV1, String> {
        FillImpactTransitionPolicyV1::create(
            RatePpm::from_unit_interval(500_000).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(20).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(100).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            "market-math-v1".to_owned(),
        )
        .map_err(|error| error.to_string())
    }

    fn build_market_state(
        instrument_id: &str,
        open: &ParticipantOpenInput,
        tick: u64,
        state_version: u64,
        permanent_impact: RateBps,
        inventory_pressure: RateBps,
        liquidity_policy_hash: &str,
    ) -> Result<FillStagedCommitMarketStateV1, String> {
        build_market_state_for_day(
            instrument_id,
            open,
            1,
            tick,
            state_version,
            permanent_impact,
            inventory_pressure,
            liquidity_policy_hash,
        )
    }

    fn build_open_input(
        instrument_id: &str,
        day_id: u64,
        flow_policy: &crate::legacy_participant_context::LegacyParticipantFlowPolicyV1,
        flow_state: &crate::legacy_participant_context::LegacyParticipantFlowStateV1,
    ) -> Result<ParticipantOpenInput, String> {
        ParticipantOpenInput::new(
            1,
            "open-input-1".to_owned(),
            instrument_id.to_owned(),
            "b".repeat(64),
            day_id,
            "0000000001".to_owned(),
            123_456,
            "c".repeat(64),
            flow_policy.participant_policy_version,
            9,
            flow_state.state_hash.clone(),
            None,
            "f".repeat(64),
            1,
            RatePpm::from_ppm(-250_000).map_err(|error| error.to_string())?,
            RatePpm::from_ppm(100_000).map_err(|error| error.to_string())?,
            RatePpm::from_ppm(0).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(500_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(300_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(200_000).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(-12_345).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(750_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(250_000).map_err(|error| error.to_string())?,
            Quantity::from_units(1_000).map_err(|error| error.to_string())?,
            DataQuality::Valid,
        )
        .map_err(|error| error.to_string())
    }

    fn build_context_for_day(
        instrument_id: &str,
        day_id: u64,
    ) -> Result<(ParticipantOpenInput, LegacyParticipantMarketContextV1), String> {
        let (flow_policy, flow_state) =
            test_fixture_policy_state(instrument_id, day_id, "0000000001")?;
        let open = build_open_input(instrument_id, day_id, &flow_policy, &flow_state)?;
        let context = test_fixture_context_from_open(open.clone(), flow_policy, flow_state)?;
        Ok((open, context))
    }

    fn removed_prefix_chain_digest(
        initial_snapshot: &RuntimeFillSnapshotV1,
        context: Option<&LegacyParticipantMarketContextV1>,
    ) -> Result<String, String> {
        let empty = empty_removed_prefix_digest(CURRENT_SEALED_SCHEMA_VERSION)?;
        let mut writer = CanonicalWriter::new("SECTOR_BOURSE_RUNTIME_FILL_REMOVED_PREFIX_CHAIN_V2")
            .map_err(|error| error.to_string())?;
        canonical_text(&mut writer, &empty)?;
        canonical_text(&mut writer, "state")?;
        RuntimeFillSnapshotV1::append_market_state_fields(&mut writer, initial_snapshot, 0)
            .map_err(|error| error.to_string())?;
        if let Some(context) = context {
            canonical_text(&mut writer, context.context_hash())?;
        }
        canonical_text(&mut writer, "0")?;
        Ok(writer.finish_hex())
    }

    fn build_cross_day_legacy_fill(
        instrument_id: &str,
    ) -> Result<
        (
            LegacyFillSnapshotV1,
            LegacyParticipantMarketContextV1,
            LegacyParticipantMarketContextV1,
        ),
        String,
    > {
        let fill_policy = build_fill_policy()?;
        let (open_day_one, context_day_one) = build_context_for_day(instrument_id, 1)?;
        let (open_day_two, context_day_two) = build_context_for_day(instrument_id, 2)?;
        let first = build_market_state_for_day(
            instrument_id,
            &open_day_one,
            1,
            0,
            1,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let second = build_market_state_for_day(
            instrument_id,
            &open_day_two,
            2,
            0,
            1,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let base = RuntimeFillSnapshotV1::new(vec![first, second], Vec::new(), fill_policy)
            .map_err(|error| error.to_string())?;
        let contexts = vec![Some(context_day_one.clone()), Some(context_day_two.clone())];
        let state_hash = compute_context_aware_snapshot_hash(&base, &contexts)?;
        Ok((
            LegacyFillSnapshotV1::from_verified_parts(base, contexts, state_hash)?,
            context_day_one,
            context_day_two,
        ))
    }

    fn encode_v4_portfolio(
        portfolio: &LegacyParticipantFillPortfolioV1,
        ledger: &LegacyLedgerIndex,
    ) -> Result<String, String> {
        let markets = portfolio
            .markets()
            .iter()
            .map(|(instrument_id, fills)| {
                let fills_object = parse_object(&fills.encode_referenced_json(4, ledger)?)
                    .map_err(|error| error.to_string())?;
                Ok(JsonValue::Object(JsonObject {
                    members: vec![
                        (
                            "instrument_id".to_owned(),
                            JsonValue::String(instrument_id.clone()),
                        ),
                        ("fills".to_owned(), JsonValue::Object(fills_object)),
                    ],
                }))
            })
            .collect::<Result<Vec<_>, String>>()?;
        let root = JsonObject {
            members: vec![
                ("schema_version".to_owned(), JsonValue::Integer(1)),
                (
                    "canonical_encoding_version".to_owned(),
                    JsonValue::Integer(4),
                ),
                (
                    "primary_instrument_id".to_owned(),
                    JsonValue::String(portfolio.base().primary_instrument_id().to_owned()),
                ),
                ("markets".to_owned(), JsonValue::Array(markets)),
                (
                    "portfolio_hash".to_owned(),
                    JsonValue::String(portfolio.state_hash().to_owned()),
                ),
            ],
        };
        Ok(JsonValue::Object(root).to_json_text())
    }

    fn compact_envelope(
        expanded: &str,
        version: u32,
        business_hash: &str,
    ) -> Result<String, String> {
        let mut encoder = DeflateEncoder::new(Vec::new(), Compression::default());
        encoder
            .write_all(expanded.as_bytes())
            .map_err(|error| error.to_string())?;
        let compressed = encoder.finish().map_err(|error| error.to_string())?;
        let payload = format!("SXBZ1:{}", base64_encode(&compressed));
        Ok(format!(
            concat!(
                "{{\"schema_version\":1,\"canonical_encoding_version\":{},",
                "\"payload_codec\":\"SXBZ1\",\"expanded_java_chars\":{},",
                "\"payload_java_chars\":{},\"expanded_sha256\":\"{}\",",
                "\"payload_sha256\":\"{}\",\"portfolio_hash\":\"{}\",",
                "\"payload\":\"{}\"}}"
            ),
            version,
            expanded.encode_utf16().count(),
            payload.encode_utf16().count(),
            hash_text(expanded),
            hash_text(&payload),
            business_hash,
            payload
        ))
    }

    fn base64_encode(source: &[u8]) -> String {
        const TABLE: &[u8; 64] =
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let mut output = String::new();
        let mut chunks = source.chunks_exact(3);
        for chunk in &mut chunks {
            output.push(char::from(TABLE[usize::from(chunk[0] >> 2)]));
            output.push(char::from(
                TABLE[usize::from(((chunk[0] & 0x03) << 4) | (chunk[1] >> 4))],
            ));
            output.push(char::from(
                TABLE[usize::from(((chunk[1] & 0x0f) << 2) | (chunk[2] >> 6))],
            ));
            output.push(char::from(TABLE[usize::from(chunk[2] & 0x3f)]));
        }
        match chunks.remainder() {
            [first] => {
                output.push(char::from(TABLE[usize::from(first >> 2)]));
                output.push(char::from(TABLE[usize::from((first & 0x03) << 4)]));
                output.push('=');
                output.push('=');
            }
            [first, second] => {
                output.push(char::from(TABLE[usize::from(first >> 2)]));
                output.push(char::from(
                    TABLE[usize::from(((first & 0x03) << 4) | (second >> 4))],
                ));
                output.push(char::from(TABLE[usize::from((second & 0x0f) << 2)]));
                output.push('=');
            }
            [] => {}
            _ => {}
        }
        output
    }

    #[allow(clippy::too_many_arguments)]
    fn build_market_state_for_day(
        instrument_id: &str,
        open: &ParticipantOpenInput,
        day_id: u64,
        tick: u64,
        state_version: u64,
        permanent_impact: RateBps,
        inventory_pressure: RateBps,
        liquidity_policy_hash: &str,
    ) -> Result<FillStagedCommitMarketStateV1, String> {
        let impact = ImpactState::new(
            1,
            1,
            instrument_id.to_owned(),
            permanent_impact,
            RateBps::from_minor_units(100).map_err(|error| error.to_string())?,
            inventory_pressure,
            RateBps::from_minor_units(100).map_err(|error| error.to_string())?,
            None,
            None,
            0,
            0,
            "market-math-v1".to_owned(),
            1,
        )
        .map_err(|error| error.to_string())?;
        let snapshot = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            tick,
            day_id,
            "0000000001".to_owned(),
            Price::from_raw(10_000).map_err(|error| error.to_string())?,
            Price::from_raw(9_900).map_err(|error| error.to_string())?,
            Price::from_raw(10_100).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            Quantity::from_units(1).map_err(|error| error.to_string())?,
            Quantity::from_units(100).map_err(|error| error.to_string())?,
            Quantity::from_units(10).map_err(|error| error.to_string())?,
            Quantity::from_units(20).map_err(|error| error.to_string())?,
            Quantity::from_units(0).map_err(|error| error.to_string())?,
            permanent_impact,
            RateBps::from_minor_units(20).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(100).map_err(|error| error.to_string())?,
            inventory_pressure,
            RateBps::from_minor_units(100).map_err(|error| error.to_string())?,
            1,
            impact.impact_state_hash().to_owned(),
            1,
            liquidity_policy_hash.to_owned(),
            "e".repeat(64),
            open.input_id().to_owned(),
            open.input_hash().to_owned(),
            "liquidity-input-1".to_owned(),
            "a".repeat(64),
            state_version,
        )
        .map_err(|error| error.to_string())?;
        let day_state = LiquidityDayState::new(
            1,
            1,
            instrument_id.to_owned(),
            day_id,
            "0000000001".to_owned(),
            1,
            liquidity_policy_hash.to_owned(),
            open.input_id().to_owned(),
            open.input_hash().to_owned(),
            Quantity::from_units(100).map_err(|error| error.to_string())?,
            2,
            1,
            "d".repeat(64),
            vec![
                Quantity::from_units(10).map_err(|error| error.to_string())?,
                Quantity::from_units(20).map_err(|error| error.to_string())?,
            ],
            vec![
                Quantity::from_units(10).map_err(|error| error.to_string())?,
                Quantity::from_units(10).map_err(|error| error.to_string())?,
            ],
            "e".repeat(64),
            RatePpm::from_unit_interval(1_000_000).map_err(|error| error.to_string())?,
            Quantity::from_units(20).map_err(|error| error.to_string())?,
            Quantity::from_units(0).map_err(|error| error.to_string())?,
            // 每个游戏日独立从零开始累计，避免把前一日耗尽状态带入新日开盘。
            vec![
                Quantity::from_units(0).map_err(|error| error.to_string())?,
                Quantity::from_units(0).map_err(|error| error.to_string())?,
            ],
            tick,
            0,
            state_version,
        )
        .map_err(|error| error.to_string())?;
        FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            day_state,
            impact,
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            Price::from_raw(10_000).map_err(|error| error.to_string())?,
        )
        .map_err(|error| error.to_string())
    }

    fn record_quantity(value: i64) -> Result<Quantity, String> {
        Quantity::from_units(value).map_err(|error| error.to_string())
    }

    fn record_price(value: i64) -> Result<Price, String> {
        Price::from_raw(value).map_err(|error| error.to_string())
    }

    fn record_bps(value: i64) -> Result<RateBps, String> {
        RateBps::from_minor_units(value).map_err(|error| error.to_string())
    }

    fn record_ppm(value: i64) -> Result<RatePpm, String> {
        RatePpm::from_unit_interval(value).map_err(|error| error.to_string())
    }

    fn build_recorded_context_fixture(
        instrument_id: &str,
    ) -> Result<
        (
            LegacyFillSnapshotV1,
            LegacyLedgerIndex,
            LegacyParticipantMarketContextV1,
        ),
        String,
    > {
        let policy = build_fill_policy()?;
        let (open, context) = build_context_for_day(instrument_id, 1)?;
        let generation = "0000000001".to_owned();
        let generation_id = GenerationId::parse(&generation).map_err(|error| error.to_string())?;
        let liquidity_input_hash = "a".repeat(64);
        let market_base_hash = "b".repeat(64);
        let liquidity_policy_hash = "c".repeat(64);
        let tick_policy_hash = "d".repeat(64);
        let curve_hash = "e".repeat(64);
        let before_impact = ImpactState::new(
            1,
            1,
            instrument_id.to_owned(),
            record_bps(0)?,
            record_bps(100)?,
            record_bps(0)?,
            record_bps(100)?,
            None,
            None,
            0,
            0,
            "market-math-v1".to_owned(),
            1,
        )
        .map_err(|error| error.to_string())?;
        let after_impact = policy
            .transition(
                &before_impact,
                OrderSide::Buy,
                record_quantity(10)?,
                record_quantity(100)?,
                liquidity_input_hash.clone(),
                "fill-1".to_owned(),
                0,
                1,
                record_bps(5)?,
                2,
            )
            .map_err(|error| error.to_string())?;
        let before_snapshot = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            0,
            1,
            generation.clone(),
            record_price(10_000)?,
            record_price(9_900)?,
            record_price(10_100)?,
            record_bps(0)?,
            record_bps(0)?,
            record_quantity(1)?,
            record_quantity(100)?,
            record_quantity(10)?,
            record_quantity(20)?,
            record_quantity(0)?,
            before_impact.permanent_impact(),
            record_bps(20)?,
            before_impact.permanent_impact_cap_bps(),
            before_impact.inventory_pressure_bps(),
            before_impact.inventory_pressure_cap_bps(),
            1,
            before_impact.impact_state_hash().to_owned(),
            1,
            liquidity_policy_hash.clone(),
            market_base_hash.clone(),
            open.input_id().to_owned(),
            open.input_hash().to_owned(),
            "liquidity-input-1".to_owned(),
            liquidity_input_hash.clone(),
            1,
        )
        .map_err(|error| error.to_string())?;
        let after_snapshot = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            0,
            1,
            generation.clone(),
            record_price(10_000)?,
            record_price(9_900)?,
            record_price(10_100)?,
            record_bps(0)?,
            record_bps(0)?,
            record_quantity(1)?,
            record_quantity(100)?,
            record_quantity(10)?,
            record_quantity(20)?,
            record_quantity(10)?,
            after_impact.permanent_impact(),
            record_bps(20)?,
            after_impact.permanent_impact_cap_bps(),
            after_impact.inventory_pressure_bps(),
            after_impact.inventory_pressure_cap_bps(),
            2,
            after_impact.impact_state_hash().to_owned(),
            1,
            liquidity_policy_hash.clone(),
            market_base_hash.clone(),
            open.input_id().to_owned(),
            open.input_hash().to_owned(),
            "liquidity-input-1".to_owned(),
            liquidity_input_hash.clone(),
            2,
        )
        .map_err(|error| error.to_string())?;
        let before_day = LiquidityDayState::new(
            1,
            1,
            instrument_id.to_owned(),
            1,
            generation.clone(),
            1,
            liquidity_policy_hash.clone(),
            open.input_id().to_owned(),
            open.input_hash().to_owned(),
            record_quantity(100)?,
            2,
            1,
            tick_policy_hash.clone(),
            vec![record_quantity(10)?, record_quantity(20)?],
            vec![record_quantity(10)?, record_quantity(10)?],
            curve_hash.clone(),
            record_ppm(1_000_000)?,
            record_quantity(20)?,
            record_quantity(0)?,
            vec![record_quantity(0)?, record_quantity(0)?],
            0,
            0,
            1,
        )
        .map_err(|error| error.to_string())?;
        let after_day = LiquidityDayState::new(
            1,
            1,
            instrument_id.to_owned(),
            1,
            generation,
            1,
            liquidity_policy_hash,
            open.input_id().to_owned(),
            open.input_hash().to_owned(),
            record_quantity(100)?,
            2,
            1,
            tick_policy_hash,
            vec![record_quantity(10)?, record_quantity(20)?],
            vec![record_quantity(10)?, record_quantity(10)?],
            curve_hash,
            record_ppm(1_000_000)?,
            record_quantity(20)?,
            record_quantity(10)?,
            vec![record_quantity(10)?, record_quantity(0)?],
            1,
            1,
            2,
        )
        .map_err(|error| error.to_string())?;
        let before = FillStagedCommitMarketStateV1::with_execution(
            before_snapshot.clone(),
            before_day.clone(),
            before_impact.clone(),
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            record_price(10_000)?,
        )
        .map_err(|error| error.to_string())?;
        let after = FillStagedCommitMarketStateV1::with_execution(
            after_snapshot.clone(),
            after_day.clone(),
            after_impact.clone(),
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            record_price(10_000)?,
        )
        .map_err(|error| error.to_string())?;
        let intent = ExecutionIntentV1::new(
            "intent-fill-1".to_owned(),
            "client-fill-1".to_owned(),
            generation_id,
            instrument_id.to_owned(),
            OrderSide::Buy,
            record_quantity(10)?,
            OrderType::Market,
            OrderFillPolicy::RemainingActive,
            None,
            None,
            None,
            OrderSortKeyV1::new(
                OrderRiskPriority::Normal,
                record_price(10_000)?,
                0,
                1,
                "order-fill-1".to_owned(),
            )
            .map_err(|error| error.to_string())?,
        )
        .map_err(|error| error.to_string())?;
        let proposal = FillProposalV1::new(
            "proposal-fill-1".to_owned(),
            intent.intent_id().to_owned(),
            generation_id,
            0,
            record_quantity(10)?,
            record_price(10_000)?,
            record_price(10_000)?,
            record_bps(1)?,
            record_bps(2)?,
            record_bps(5)?,
            None,
            liquidity_input_hash.clone(),
            market_base_hash.clone(),
        )
        .map_err(|error| error.to_string())?;
        let attribution = FillParticipantImpactRecordV1::new(
            "impact-fill-1".to_owned(),
            "fill-1".to_owned(),
            generation_id,
            instrument_id.to_owned(),
            0,
            1,
            liquidity_input_hash.clone(),
            market_base_hash.clone(),
            record_quantity(10)?,
            record_price(10_000)?,
            record_quantity(0)?,
            record_quantity(10)?,
            record_quantity(0)?,
            record_quantity(10)?,
            before_impact.permanent_impact(),
            after_impact.permanent_impact(),
            before_impact.inventory_pressure_bps(),
            after_impact.inventory_pressure_bps(),
            before_snapshot.snapshot_hash().to_owned(),
            after_snapshot.snapshot_hash().to_owned(),
            before_day.liquidity_day_state_hash().to_owned(),
            after_day.liquidity_day_state_hash().to_owned(),
            before_impact.impact_state_hash().to_owned(),
            after_impact.impact_state_hash().to_owned(),
            "fill-ledger-1".to_owned(),
        )
        .map_err(|error| error.to_string())?;
        let journal = FillJournalEntryV1::new(
            "fill-journal/0000000001/fill-1/fill-ledger-1/impact-fill-1".to_owned(),
            "fill-1".to_owned(),
            generation_id,
            liquidity_input_hash,
            market_base_hash,
            "fill-ledger-1".to_owned(),
            1,
            "impact-fill-1".to_owned(),
            "proposal-fill-1".to_owned(),
            None,
            record_quantity(10)?,
            record_price(10_000)?,
            before_snapshot.snapshot_hash().to_owned(),
            after_snapshot.snapshot_hash().to_owned(),
            before_day.liquidity_day_state_hash().to_owned(),
            after_day.liquidity_day_state_hash().to_owned(),
            before_impact.impact_state_hash().to_owned(),
            after_impact.impact_state_hash().to_owned(),
            policy.policy_hash().to_owned(),
            None,
        )
        .map_err(|error| error.to_string())?;
        let ledger_transaction = LedgerTransaction::new(
            "fill-ledger-1".to_owned(),
            "account-fill".to_owned(),
            "idem/fill-1".to_owned(),
            0,
            LedgerTransactionKind::TradeSettlement,
            LedgerStatus::Committed,
            Some("fill-1".to_owned()),
            Some("sector_bourse.fill/fill-1".to_owned()),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::LongPosition,
                    Money::from_minor_units(100_000),
                )
                .map_err(|error| error.to_string())?,
                LedgerPosting::credit_posting(
                    AccountCode::CashFree,
                    Money::from_minor_units(100_000),
                )
                .map_err(|error| error.to_string())?,
            ],
        )
        .map_err(|error| error.to_string())?;
        let record = FillStagedCommitRecordV1::new_envelope(
            "fill-1".to_owned(),
            "account-fill".to_owned(),
            generation_id,
            before.clone(),
            after.clone(),
            intent,
            proposal,
            None,
            ledger_transaction.clone(),
            Money::from_minor_units(0),
            "fill-ledger-1".to_owned(),
            attribution,
            journal,
            policy.clone(),
            None,
        )
        .map_err(|error| error.to_string())?;
        let base = RuntimeFillSnapshotV1::new(vec![before, after], vec![record], policy)
            .map_err(|error| error.to_string())?;
        let contexts = vec![Some(context.clone()), Some(context.clone())];
        let state_hash = compute_context_aware_snapshot_hash(&base, &contexts)?;
        let legacy = LegacyFillSnapshotV1::from_verified_parts(base, contexts, state_hash)?;
        let ledger_snapshot = LedgerSnapshot::new(BTreeMap::from([(
            "account-fill".to_owned(),
            vec![ledger_transaction],
        )]))
        .map_err(|error| error.to_string())?;
        let ledger = LegacyLedgerIndex::from_snapshot(&ledger_snapshot)?;
        Ok((legacy, ledger, context))
    }

    #[test]
    fn full_snapshot_round_trip_preserves_payload_and_legacy_hashes() -> Result<(), String> {
        let fixture = build_fill_fixture("instrument-fill", true)?;
        let encoded = fixture.legacy.encode_v1_json()?;
        assert!(encoded.contains("SXB-PMC-1:"));
        let decoded = decode_legacy_fill_snapshot_object(
            parse_object(&encoded).map_err(|error| error.to_string())?,
        )?;
        assert_eq!(decoded, fixture.legacy);
        assert_eq!(decoded.state_hash(), fixture.legacy.state_hash());
        assert_eq!(
            decoded.participant_contexts(),
            fixture.legacy.participant_contexts()
        );
        assert_ne!(decoded.state_hash(), decoded.base().state_hash());
        let production_states = decoded.market_states_with_context()?;
        assert_eq!(
            production_states.len(),
            decoded.base().market_history().len()
        );
        assert_eq!(
            production_states[0].participant_context_hash(),
            decoded.participant_contexts()[0]
                .as_ref()
                .map(crate::LegacyParticipantMarketContextV1::context_hash)
        );

        let without_context = build_fill_fixture("instrument-fill", false)?;
        let plain = without_context.legacy.encode_v1_json()?;
        assert_eq!(
            plain,
            encode_runtime_fill_snapshot(&without_context.base)
                .map_err(|error| error.to_string())?
        );
        assert!(decode_legacy_fill_snapshot_object(
            parse_object(&plain).map_err(|error| error.to_string())?
        )?
        .participant_contexts()
        .iter()
        .all(Option::is_none));
        assert!(without_context
            .legacy
            .market_states_with_context()?
            .iter()
            .all(|state| state.participant_context().is_none()));
        Ok(())
    }

    #[test]
    fn corrupted_embedded_context_and_hash_fail_closed() -> Result<(), String> {
        let fixture = build_fill_fixture("instrument-fill", true)?;
        let encoded = fixture.legacy.encode_v1_json()?;
        let context_payload = fixture
            .context
            .as_ref()
            .ok_or_else(|| "fixture context missing".to_owned())?
            .canonical_payload();
        for (label, corrupt) in [
            ("prefix", encoded.replacen("SXB-PMC-1:", "SXB-PMC-2:", 1)),
            (
                "truncated",
                encoded.replacen(
                    context_payload,
                    &context_payload[..context_payload.len().saturating_sub(4)],
                    1,
                ),
            ),
            (
                "contextless-hash",
                encoded.replacen(fixture.legacy.state_hash(), fixture.base.state_hash(), 1),
            ),
            (
                "snapshot-binding",
                encoded.replacen(
                    "\"participant_open_input_hash\":\"",
                    "\"participant_open_input_hash\":\"0",
                    1,
                ),
            ),
        ] {
            assert_ne!(corrupt, encoded, "{label} corruption did not change source");
            assert!(
                decode_legacy_fill_snapshot_object(
                    parse_object(&corrupt).map_err(|error| error.to_string())?
                )
                .is_err(),
                "{label} corruption unexpectedly accepted"
            );
        }
        Ok(())
    }

    #[test]
    fn same_day_context_change_is_rejected_even_with_recomputed_hashes() -> Result<(), String> {
        let fixture = build_fill_fixture("instrument-fill", true)?;
        let context = fixture
            .context
            .clone()
            .ok_or_else(|| "fixture context missing".to_owned())?;
        let changed = test_fixture_context_with_added_signal(&context)?;
        let first = fixture.base.market_history()[0].clone();
        let flow_policy = test_fixture_policy_state("instrument-fill", 1, "0000000001")?.0;
        let open = ParticipantOpenInput::new(
            1,
            "open-input-1".to_owned(),
            "instrument-fill".to_owned(),
            "b".repeat(64),
            1,
            "0000000001".to_owned(),
            123_456,
            "c".repeat(64),
            flow_policy.participant_policy_version,
            9,
            context.open_input().participant_state_hash.clone(),
            None,
            "f".repeat(64),
            1,
            RatePpm::from_ppm(-250_000).map_err(|error| error.to_string())?,
            RatePpm::from_ppm(100_000).map_err(|error| error.to_string())?,
            RatePpm::from_ppm(0).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(500_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(300_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(200_000).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(-12_345).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(750_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(250_000).map_err(|error| error.to_string())?,
            Quantity::from_units(1_000).map_err(|error| error.to_string())?,
            DataQuality::Valid,
        )
        .map_err(|error| error.to_string())?;
        let second = build_market_state(
            "instrument-fill",
            &open,
            1,
            2,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fixture.policy.policy_hash(),
        )?;
        let base =
            RuntimeFillSnapshotV1::new(vec![first, second.clone()], vec![], fixture.policy.clone())
                .map_err(|error| error.to_string())?;
        let contexts = vec![Some(context), Some(changed)];
        let hash = compute_context_aware_snapshot_hash(&base, &contexts)?;
        let legacy = LegacyFillSnapshotV1::from_parts_unchecked(base, contexts, hash)?;
        let encoded = legacy.encode_v1_json()?;
        let error = match decode_legacy_fill_snapshot_object(
            parse_object(&encoded).map_err(|error| error.to_string())?,
        ) {
            Ok(_) => return Err("same-day context change unexpectedly accepted".to_owned()),
            Err(error) => error,
        };
        assert!(
            error.contains("same-day transition changes participant context"),
            "{error}"
        );
        Ok(())
    }

    #[test]
    fn portfolio_and_sealed_paths_preserve_multi_lane_contexts() -> Result<(), String> {
        let first = build_fill_fixture("instrument-a", true)?;
        let second = build_fill_fixture("instrument-b", true)?;
        let portfolio = LegacyParticipantFillPortfolioV1::new(
            "instrument-a".to_owned(),
            BTreeMap::from([
                ("instrument-a".to_owned(), first.legacy.clone()),
                ("instrument-b".to_owned(), second.legacy.clone()),
            ]),
        )?;
        let mut encoded =
            parse_object(&portfolio.encode_v1_json()?).map_err(|error| error.to_string())?;
        set_integer(&mut encoded, "canonical_encoding_version", 2)?;
        for value in required_array_mut(&mut encoded, "markets")? {
            let lane = value.as_object_mut().ok_or("lane must be an object")?;
            let fills = lane
                .members
                .iter_mut()
                .find_map(|(key, value)| {
                    (key == "fills")
                        .then_some(value)
                        .and_then(JsonValue::as_object_mut)
                })
                .ok_or("lane fills missing")?;
            set_integer(fills, "canonical_encoding_version", 2)?;
        }
        let encoded = JsonValue::Object(encoded).to_json_text();
        let ledger = LegacyLedgerIndex::default();
        let decoded = decode_market(
            &encoded,
            2,
            GenerationId::parse("0000000001").map_err(|error| error.to_string())?,
            &ledger,
        )
        .map_err(|error| format!("{error:?}"))?;
        let DecodedMarket::ParticipantContextFull {
            portfolio: decoded_portfolio,
            normalized_output,
        } = decoded
        else {
            return Err("expected participant-context full portfolio".to_owned());
        };
        assert_eq!(decoded_portfolio, portfolio);
        assert_eq!(normalized_output, encoded);
        assert_eq!(decoded_portfolio.markets().len(), 2);

        let initial = RuntimeFillSnapshotV1::new(
            vec![first.base.market_history()[0].clone()],
            Vec::new(),
            first.policy.clone(),
        )
        .map_err(|error| error.to_string())?;
        let lane = LegacySealedMarketLaneV1::from_parts(
            CURRENT_SEALED_SCHEMA_VERSION,
            initial,
            first.context.clone(),
            first.base.clone(),
            vec![first.context.clone()],
            first.legacy.state_hash().to_owned(),
            LegacySealedHistoryArchiveV1::from_seals(Vec::new())?,
            empty_removed_prefix_digest(CURRENT_SEALED_SCHEMA_VERSION)?,
            Vec::new(),
        )?;
        let sealed = LegacySealedMarketPortfolioV1::new(
            "instrument-a".to_owned(),
            BTreeMap::from([("instrument-a".to_owned(), lane.clone())]),
        )?;
        let sealed_json =
            encode_portfolio(&sealed, &ledger).map_err(|error| format!("{error:?}"))?;
        assert!(sealed_json.contains("SXB-PMC-1:"));
        let decoded_sealed = decode_sealed_market_portfolio_v1(&sealed_json, &ledger)
            .map_err(|error| format!("{error:?}"))?;
        assert_eq!(decoded_sealed, sealed);
        let decoded_lane = decoded_sealed
            .markets()
            .get("instrument-a")
            .ok_or("missing sealed lane")?;
        assert_eq!(
            decoded_lane.initial_participant_context(),
            first.context.as_ref()
        );
        assert_eq!(
            decoded_lane.retained_participant_contexts(),
            std::slice::from_ref(&first.context)
        );
        let initial_production = decoded_lane.initial_market_state_with_context()?;
        let retained_production = decoded_lane.retained_market_states_with_context()?;
        assert_eq!(
            initial_production.participant_context(),
            first.context.as_ref()
        );
        assert_eq!(retained_production.len(), 1);
        assert_eq!(
            retained_production[0].participant_context(),
            first.context.as_ref()
        );

        let second_initial = RuntimeFillSnapshotV1::new(
            vec![second.base.market_history()[0].clone()],
            Vec::new(),
            second.policy.clone(),
        )
        .map_err(|error| error.to_string())?;
        let second_lane = LegacySealedMarketLaneV1::from_parts(
            CURRENT_SEALED_SCHEMA_VERSION,
            second_initial,
            second.context.clone(),
            second.base.clone(),
            vec![second.context.clone()],
            second.legacy.state_hash().to_owned(),
            LegacySealedHistoryArchiveV1::from_seals(Vec::new())?,
            empty_removed_prefix_digest(CURRENT_SEALED_SCHEMA_VERSION)?,
            Vec::new(),
        )?;
        let multi_lane_sealed = LegacySealedMarketPortfolioV1::new(
            "instrument-a".to_owned(),
            BTreeMap::from([
                ("instrument-a".to_owned(), lane),
                ("instrument-b".to_owned(), second_lane),
            ]),
        )?;
        let multi_lane_json =
            encode_portfolio(&multi_lane_sealed, &ledger).map_err(|error| format!("{error:?}"))?;
        let decoded_multi_lane = decode_sealed_market_portfolio_v1(&multi_lane_json, &ledger)
            .map_err(|error| format!("{error:?}"))?;
        assert_eq!(decoded_multi_lane, multi_lane_sealed);
        assert_eq!(
            decoded_multi_lane.instrument_ids(),
            &["instrument-a", "instrument-b"]
        );
        assert!(decoded_multi_lane
            .markets()
            .values()
            .all(|lane| lane.initial_participant_context().is_some()));
        Ok(())
    }

    #[test]
    fn v4_delta_snapshot_preserves_participant_context() -> Result<(), String> {
        let fixture = build_fill_fixture("instrument-a", true)?;
        let ledger = LegacyLedgerIndex::default();
        let delta = fixture.legacy.encode_referenced_json(4, &ledger)?;
        assert!(delta.contains("\"canonical_encoding_version\":4"));
        let decoded = decode_market(
            &delta,
            4,
            GenerationId::parse("0000000001").map_err(|error| error.to_string())?,
            &ledger,
        )
        .map_err(|error| format!("{error:?}"))?;
        let DecodedMarket::ParticipantContextFull {
            portfolio,
            normalized_output,
        } = decoded
        else {
            return Err("expected participant-context v4 full portfolio".to_owned());
        };
        assert_eq!(
            portfolio.markets().get("instrument-a"),
            Some(&fixture.legacy)
        );
        assert_eq!(normalized_output, portfolio.encode_v1_json()?);
        Ok(())
    }

    #[test]
    fn valid_cross_day_context_change_round_trips_through_v4_delta() -> Result<(), String> {
        let fill_policy = build_fill_policy()?;
        let (open_day_one, context_day_one) = build_context_for_day("instrument-a", 1)?;
        let (open_day_two, context_day_two) = build_context_for_day("instrument-a", 2)?;
        let first = build_market_state_for_day(
            "instrument-a",
            &open_day_one,
            1,
            0,
            1,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let second = build_market_state_for_day(
            "instrument-a",
            &open_day_two,
            2,
            0,
            1,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let base = RuntimeFillSnapshotV1::new(vec![first, second], Vec::new(), fill_policy.clone())
            .map_err(|error| error.to_string())?;
        let contexts = vec![Some(context_day_one.clone()), Some(context_day_two.clone())];
        let state_hash = compute_context_aware_snapshot_hash(&base, &contexts)?;
        let legacy = LegacyFillSnapshotV1::from_verified_parts(base, contexts, state_hash)?;
        let ledger = LegacyLedgerIndex::default();
        let delta = legacy.encode_referenced_json(4, &ledger)?;
        assert!(
            delta.contains("\"path\":\"participant_context_payload\""),
            "{delta}"
        );
        let decoded = decode_market(
            &delta,
            4,
            GenerationId::parse("0000000001").map_err(|error| error.to_string())?,
            &ledger,
        )
        .map_err(|error| format!("{error:?}"))?;
        let DecodedMarket::ParticipantContextFull {
            portfolio,
            normalized_output,
        } = decoded
        else {
            return Err("expected participant-context v4 portfolio".to_owned());
        };
        let decoded_fill = portfolio
            .markets()
            .get("instrument-a")
            .ok_or("missing participant-context v4 lane")?;
        assert_eq!(decoded_fill, &legacy);
        assert_eq!(
            decoded_fill.participant_contexts(),
            [Some(context_day_one), Some(context_day_two)]
        );
        assert_eq!(normalized_output, portfolio.encode_v1_json()?);
        Ok(())
    }

    #[test]
    fn v4_portfolio_and_compact_envelope_preserve_context_delta() -> Result<(), String> {
        let (legacy, _, _) = build_cross_day_legacy_fill("instrument-a")?;
        let portfolio = LegacyParticipantFillPortfolioV1::new(
            "instrument-a".to_owned(),
            BTreeMap::from([("instrument-a".to_owned(), legacy)]),
        )?;
        let ledger = LegacyLedgerIndex::default();
        let expanded = encode_v4_portfolio(&portfolio, &ledger)?;
        assert!(expanded.contains("\"path\":\"participant_context_payload\""));
        let generation = GenerationId::parse("0000000001").map_err(|error| error.to_string())?;

        let decoded = decode_market(&expanded, 4, generation, &ledger)
            .map_err(|error| format!("{error:?}"))?;
        let DecodedMarket::ParticipantContextFull {
            portfolio: decoded_portfolio,
            normalized_output,
        } = decoded
        else {
            return Err("expected participant-context v4 portfolio".to_owned());
        };
        assert_eq!(decoded_portfolio, portfolio);
        assert_eq!(normalized_output, expanded);

        let compact = compact_envelope(&expanded, 4, portfolio.state_hash())?;
        let decoded_compact = decode_market(&compact, 4, generation, &ledger)
            .map_err(|error| format!("{error:?}"))?;
        let DecodedMarket::ParticipantContextFull {
            portfolio: decoded_compact_portfolio,
            normalized_output: compact_normalized,
        } = decoded_compact
        else {
            return Err("expected compact participant-context v4 portfolio".to_owned());
        };
        assert_eq!(decoded_compact_portfolio, portfolio);
        assert_eq!(compact_normalized, compact);
        Ok(())
    }

    #[test]
    fn compacted_sealed_lane_preserves_initial_base_and_tail_contexts() -> Result<(), String> {
        let fill_policy = build_fill_policy()?;
        let (open_day_one, context_day_one) = build_context_for_day("instrument-a", 1)?;
        let (open_day_two, context_day_two) = build_context_for_day("instrument-a", 2)?;
        let initial_state = build_market_state_for_day(
            "instrument-a",
            &open_day_one,
            1,
            0,
            1,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let window_base = build_market_state_for_day(
            "instrument-a",
            &open_day_two,
            2,
            0,
            1,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let window_tail = build_market_state_for_day(
            "instrument-a",
            &open_day_two,
            2,
            1,
            2,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(0).map_err(|error| error.to_string())?,
            fill_policy.policy_hash(),
        )?;
        let initial_snapshot =
            RuntimeFillSnapshotV1::new(vec![initial_state], Vec::new(), fill_policy.clone())
                .map_err(|error| error.to_string())?;
        let retained_snapshot = RuntimeFillSnapshotV1::new(
            vec![window_base.clone(), window_tail],
            Vec::new(),
            fill_policy.clone(),
        )
        .map_err(|error| error.to_string())?;
        let retained_contexts = vec![Some(context_day_two.clone()), Some(context_day_two.clone())];
        let retained_state_hash =
            compute_context_aware_snapshot_hash(&retained_snapshot, &retained_contexts)?;
        let removed_prefix_digest =
            removed_prefix_chain_digest(&initial_snapshot, Some(&context_day_one))?;
        let lane = LegacySealedMarketLaneV1::from_parts(
            CURRENT_SEALED_SCHEMA_VERSION,
            initial_snapshot.clone(),
            Some(context_day_one.clone()),
            retained_snapshot.clone(),
            retained_contexts.clone(),
            retained_state_hash.clone(),
            LegacySealedHistoryArchiveV1::from_seals(Vec::new())?,
            removed_prefix_digest.clone(),
            Vec::new(),
        )?;
        assert!(lane.is_compacted());
        assert_eq!(lane.retained_state_hash(), retained_state_hash);
        assert_eq!(lane.retained_market_state_count(), 2);
        assert_eq!(lane.display_history().len(), 2);

        let portfolio = LegacySealedMarketPortfolioV1::new(
            "instrument-a".to_owned(),
            BTreeMap::from([("instrument-a".to_owned(), lane)]),
        )?;
        let ledger = LegacyLedgerIndex::default();
        let encoded =
            encode_portfolio(&portfolio, &ledger).map_err(|error| format!("{error:?}"))?;
        let decoded = decode_sealed_market_portfolio_v1(&encoded, &ledger)
            .map_err(|error| format!("{error:?}"))?;
        assert_eq!(decoded, portfolio);
        let decoded_lane = decoded
            .markets()
            .get("instrument-a")
            .ok_or("missing compacted sealed lane")?;
        assert!(decoded_lane.is_compacted());
        assert_eq!(
            decoded_lane.initial_participant_context(),
            Some(&context_day_one)
        );
        assert_eq!(
            decoded_lane.retained_participant_contexts(),
            retained_contexts.as_slice()
        );
        assert_eq!(decoded_lane.removed_prefix_digest(), removed_prefix_digest);

        let single_base =
            RuntimeFillSnapshotV1::new(vec![window_base], Vec::new(), fill_policy.clone())
                .map_err(|error| error.to_string())?;
        let changed_context = test_fixture_context_with_added_signal(&context_day_two)?;
        let changed_contexts = vec![Some(changed_context)];
        let changed_hash = compute_context_aware_snapshot_hash(&single_base, &changed_contexts)?;
        let error = LegacySealedMarketLaneV1::from_parts(
            CURRENT_SEALED_SCHEMA_VERSION,
            single_base.clone(),
            Some(context_day_two),
            single_base.clone(),
            changed_contexts,
            changed_hash,
            LegacySealedHistoryArchiveV1::from_seals(Vec::new())?,
            empty_removed_prefix_digest(CURRENT_SEALED_SCHEMA_VERSION)?,
            Vec::new(),
        )
        .err()
        .ok_or("context-only compaction should require a non-empty removed prefix digest")?;
        assert!(
            error.contains("must commit a non-empty removed prefix digest"),
            "{error}"
        );
        Ok(())
    }

    #[test]
    fn mixed_context_and_plain_lanes_keep_sidecar_alignment() -> Result<(), String> {
        let with_context = build_fill_fixture("instrument-a", true)?;
        let plain = build_fill_fixture("instrument-b", false)?;
        let portfolio = LegacyParticipantFillPortfolioV1::new(
            "instrument-a".to_owned(),
            BTreeMap::from([
                ("instrument-a".to_owned(), with_context.legacy.clone()),
                ("instrument-b".to_owned(), plain.legacy.clone()),
            ]),
        )?;
        let mut encoded =
            parse_object(&portfolio.encode_v1_json()?).map_err(|error| error.to_string())?;
        set_integer(&mut encoded, "canonical_encoding_version", 2)?;
        for value in required_array_mut(&mut encoded, "markets")? {
            let lane = value.as_object_mut().ok_or("lane must be an object")?;
            let fills = lane
                .members
                .iter_mut()
                .find_map(|(key, value)| {
                    (key == "fills")
                        .then_some(value)
                        .and_then(JsonValue::as_object_mut)
                })
                .ok_or("lane fills missing")?;
            set_integer(fills, "canonical_encoding_version", 2)?;
        }
        let source = JsonValue::Object(encoded).to_json_text();
        let ledger = LegacyLedgerIndex::default();
        let decoded = decode_market(
            &source,
            2,
            GenerationId::parse("0000000001").map_err(|error| error.to_string())?,
            &ledger,
        )
        .map_err(|error| format!("{error:?}"))?;
        let DecodedMarket::ParticipantContextFull {
            portfolio: decoded_portfolio,
            normalized_output,
        } = decoded
        else {
            return Err("expected mixed participant-context portfolio".to_owned());
        };
        assert_eq!(decoded_portfolio, portfolio);
        assert_eq!(normalized_output, source);
        assert!(decoded_portfolio.markets()["instrument-a"].has_participant_contexts());
        assert!(!decoded_portfolio.markets()["instrument-b"].has_participant_contexts());
        assert_eq!(
            decoded_portfolio.markets()["instrument-b"].participant_contexts(),
            &[None]
        );
        Ok(())
    }

    #[test]
    fn context_snapshot_with_fill_record_round_trips_referenced_and_sealed() -> Result<(), String> {
        let (legacy, ledger, context) = build_recorded_context_fixture("instrument-fill")?;
        assert_eq!(legacy.base().records().len(), 1);
        let encoded_v1 = legacy.encode_v1_json()?;
        let decoded_v1 = decode_legacy_fill_snapshot_object(
            parse_object(&encoded_v1).map_err(|error| error.to_string())?,
        )?;
        assert_eq!(decoded_v1, legacy);
        assert_eq!(decoded_v1.base().records().len(), 1);

        let generation = GenerationId::parse("0000000001").map_err(|error| error.to_string())?;
        for version in [2, 4] {
            let referenced = legacy.encode_referenced_json(version, &ledger)?;
            assert!(
                referenced.contains("\"transaction_id\":\"fill-ledger-1\""),
                "v{version} referenced fill record was not collapsed"
            );
            assert!(
                !referenced.contains("\"transaction\":{"),
                "v{version} kept an embedded transaction"
            );
            let decoded = decode_market(&referenced, version, generation, &ledger)
                .map_err(|error| format!("{error:?}"))?;
            let DecodedMarket::ParticipantContextFull {
                portfolio,
                normalized_output,
            } = decoded
            else {
                return Err(format!("expected participant-context v{version} portfolio"));
            };
            assert_eq!(portfolio.markets()["instrument-fill"], legacy);
            assert_eq!(normalized_output, portfolio.encode_v1_json()?);
        }

        let initial_snapshot = RuntimeFillSnapshotV1::new(
            vec![legacy.base().market_history()[0].clone()],
            Vec::new(),
            legacy.base().impact_transition_policy().clone(),
        )
        .map_err(|error| error.to_string())?;
        let archive = LegacySealedHistoryArchiveV1::from_seals(Vec::new())?;
        let removed_prefix_digest = empty_removed_prefix_digest(CURRENT_SEALED_SCHEMA_VERSION)?;
        let retained_contexts = legacy.participant_contexts().to_vec();
        let lane = LegacySealedMarketLaneV1::from_parts(
            CURRENT_SEALED_SCHEMA_VERSION,
            initial_snapshot.clone(),
            Some(context.clone()),
            legacy.base().clone(),
            retained_contexts.clone(),
            legacy.state_hash().to_owned(),
            archive.clone(),
            removed_prefix_digest.clone(),
            Vec::new(),
        )?;
        assert_eq!(lane.retained_records().len(), 1);
        let portfolio = LegacySealedMarketPortfolioV1::new(
            "instrument-fill".to_owned(),
            BTreeMap::from([("instrument-fill".to_owned(), lane)]),
        )?;
        let encoded =
            encode_portfolio(&portfolio, &ledger).map_err(|error| format!("{error:?}"))?;
        assert!(encoded.contains("\"transaction_id\":\"fill-ledger-1\""));
        let decoded = decode_sealed_market_portfolio_v1(&encoded, &ledger)
            .map_err(|error| format!("{error:?}"))?;
        assert_eq!(decoded, portfolio);
        assert_eq!(decoded.retained_fill_record_count(), 1);
        assert_eq!(
            decoded.markets()["instrument-fill"].retained_participant_contexts(),
            retained_contexts.as_slice()
        );

        let error = LegacySealedMarketLaneV1::from_parts(
            CURRENT_SEALED_SCHEMA_VERSION,
            initial_snapshot,
            Some(context),
            legacy.base().clone(),
            retained_contexts,
            "0".repeat(64),
            archive,
            removed_prefix_digest,
            Vec::new(),
        )
        .err()
        .ok_or("tampered sealed retained state_hash was accepted")?;
        assert!(
            error.contains("sealed retained snapshot state_hash mismatch"),
            "{error}"
        );
        Ok(())
    }

    #[test]
    fn cross_day_context_presence_changes_round_trip_and_same_day_removal_is_rejected(
    ) -> Result<(), String> {
        let fill_policy = build_fill_policy()?;
        let (open_day_one, context_day_one) = build_context_for_day("instrument-a", 1)?;
        let (open_day_two, context_day_two) = build_context_for_day("instrument-a", 2)?;
        let first = build_market_state_for_day(
            "instrument-a",
            &open_day_one,
            1,
            0,
            1,
            record_bps(0)?,
            record_bps(0)?,
            fill_policy.policy_hash(),
        )?;
        let second = build_market_state_for_day(
            "instrument-a",
            &open_day_two,
            2,
            0,
            1,
            record_bps(0)?,
            record_bps(0)?,
            fill_policy.policy_hash(),
        )?;
        let base = RuntimeFillSnapshotV1::new(vec![first, second], Vec::new(), fill_policy.clone())
            .map_err(|error| error.to_string())?;
        let ledger = LegacyLedgerIndex::default();
        let generation = GenerationId::parse("0000000001").map_err(|error| error.to_string())?;

        for (label, contexts) in [
            ("added", vec![None, Some(context_day_two.clone())]),
            ("removed", vec![Some(context_day_one.clone()), None]),
        ] {
            let state_hash = compute_context_aware_snapshot_hash(&base, &contexts)?;
            let legacy = LegacyFillSnapshotV1::from_verified_parts(
                base.clone(),
                contexts.clone(),
                state_hash,
            )?;
            let delta = legacy.encode_referenced_json(4, &ledger)?;
            assert!(
                delta.contains("\"path\":\"\""),
                "{label} context presence change was not represented by a root replacement: {delta}"
            );
            let decoded = decode_market(&delta, 4, generation, &ledger)
                .map_err(|error| format!("{error:?}"))?;
            let DecodedMarket::ParticipantContextFull {
                portfolio,
                normalized_output,
            } = decoded
            else {
                return Err(format!(
                    "expected participant-context v4 portfolio for {label} context change"
                ));
            };
            let decoded_fill = &portfolio.markets()["instrument-a"];
            assert_eq!(decoded_fill.participant_contexts(), contexts.as_slice());
            assert_eq!(normalized_output, portfolio.encode_v1_json()?);
        }

        let same_day_first = build_market_state_for_day(
            "instrument-a",
            &open_day_one,
            1,
            0,
            1,
            record_bps(0)?,
            record_bps(0)?,
            fill_policy.policy_hash(),
        )?;
        let same_day_second = build_market_state_for_day(
            "instrument-a",
            &open_day_one,
            1,
            1,
            2,
            record_bps(0)?,
            record_bps(0)?,
            fill_policy.policy_hash(),
        )?;
        let same_day_base = RuntimeFillSnapshotV1::new(
            vec![same_day_first, same_day_second],
            Vec::new(),
            fill_policy,
        )
        .map_err(|error| error.to_string())?;
        let error = LegacyFillSnapshotV1::from_verified_parts(
            same_day_base,
            vec![Some(context_day_one), None],
            String::new(),
        )
        .err()
        .ok_or("same-day context removal was accepted")?;
        assert!(
            error.contains("same-day transition changes participant context"),
            "{error}"
        );
        Ok(())
    }

    #[test]
    fn raw_record_hash_matches_frozen_market_v2_snapshot_hash() -> Result<(), String> {
        const ACCOUNTS_V2: &str = include_str!("../tests/vectors/accounts-v2.json");
        const MARKET_V2: &str = include_str!("../tests/vectors/market-v2.json");
        let ledger_snapshot =
            extract_accounts_ledger(ACCOUNTS_V2, 2).ok_or("missing accounts ledger")?;
        let ledger = LegacyLedgerIndex::from_snapshot(&ledger_snapshot)?;
        let root = parse_object(MARKET_V2).map_err(|error| error.to_string())?;
        let lane = required_array(&root, "markets")?
            .first()
            .and_then(JsonValue::as_object)
            .ok_or("market lane is missing")?;
        let mut fills = required_object(lane, "fills")?.clone();
        let policy =
            decode_policy_from_object(&required_object(&fills, "impact_policy")?.to_json_text())?;
        let mut states = Vec::new();
        for value in required_array(&fills, "market_history")? {
            states.push(decode_base_market_state(
                value.as_object().ok_or("market state must be an object")?,
            )?);
        }
        expand_transaction_references(required_array_mut(&mut fills, "journal_records")?, &ledger)?;
        let records = required_array(&fills, "journal_records")?;
        let computed = compute_base_snapshot_hash_for_decode(&states, &policy, records)?;
        assert_eq!(
            computed,
            "ce552fd17d5ff54a4c5836d18457b7cfa5792e8b6cbe46ac5a476a787f8e0dcf"
        );
        Ok(())
    }
}
