//! 开发者模式市场数据集录制的 ABI158 handle 投影。
//!
//! 职责：从当前 committed market handle 生成 `market-dataset-v1` JSON、维护 manifest、
//! 按内容哈希原子写入不可变观察文件，并写入 Java 提供的战役训练归档目录；v3 参与者
//! 上下文还会同步导出零售/机构/势力实现流与净资金压力，供训练和图表直接消费。
//! 边界：不修改 handle、账户、订单、账本或存档状态；不读取游戏 API；所有 JSON 字段映射与写入
//! 规则都在 Rust 单源完成。

use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};
use sxb_application::{
    project_participant_flow, LiveMarketStateV1, ParticipantFlowEventFactV1,
    ParticipantFlowOpenFactV1, ParticipantFlowPolicyFactV1, ParticipantFlowProjectionFactV1,
    ParticipantFlowStateFactV1, MARKET_WAVE_MODEL_VERSION,
};
use sxb_corporate::{CompanyLifecycleStateV1, IndustryDisruptionLedgerSnapshotV1};
use sxb_market::FillStagedCommitMarketStateV1;
use sxb_market::ParticipantMarketContextV1;

use super::{run_handle, LiveFailure, Observation};

const SCHEMA_VERSION: u32 = 1;
const DATASET_ID: &str = "market-dataset-v1";
// Java 传入的根已经是 `<saveDir>/sector_bourse/datasets/<scopeId>`；这里只追加具体数据集目录。
const DATASET_RELATIVE_ROOT: &str = "market-dataset-v1";
const COMPANY_DISRUPTION_DATASET_ID: &str = "company-disruption-observation-v1";
const COMPANY_DISRUPTION_DATASET_RELATIVE_ROOT: &str = "company-disruption-observation-v1";
const MANIFEST_FILE: &str = "dataset.json";
const ARCHIVE_MANIFEST_FILE: &str = "training-archive.json";
const ARCHIVE_FORMAT: &str = "sector-bourse-training-archive-v1";
const MANIFEST_FORMAT: &str = "one JSON document per committed generation/day/tick";
const MANIFEST_RECORDS: &str = "one market observation per instrument";
const COMPANY_MANIFEST_RECORDS: &str = "one disruption observation per company";
const STATUS_RECORDED: &str = "RECORDED";
const STATUS_ALREADY_RECORDED: &str = "ALREADY_RECORDED";
const STATUS_PROJECTED: &str = "PROJECTED";
const STATUS_QUEUED: &str = "QUEUED";
const STATUS_QUEUED_TRIMMED: &str = "QUEUED_TRIMMED";
const STATUS_FLUSHED: &str = "FLUSHED";
const STATUS_EMPTY: &str = "EMPTY";
const STATUS_DISCARDED: &str = "DISCARDED";
const STATUS_SKIPPED: &str = "SKIPPED";
const ACTION_ENQUEUE: &str = "ENQUEUE";
const ACTION_FLUSH: &str = "FLUSH";
const ACTION_DISCARD: &str = "DISCARD";
// 训练采集是开发者诊断资源，不是玩法业务容量。长时间不保存或连续保存失败时，每个 handle
// 只保留最近 1024 个未落盘观察，超出后淘汰最旧项；该限制不会阻止游戏推进、交易或正式存档。
const MAX_PENDING_DATASET_OBSERVATIONS_PER_HANDLE_V1: usize = 1_024;

static NEXT_TEMP_ID: AtomicU64 = AtomicU64::new(1);

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct RecordMarketDatasetRequest {
    pub(super) schema_version: u32,
    pub(super) common_root: String,
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
    pub(super) expected_day_id: u64,
    pub(super) expected_tick: u64,
    pub(super) developer_mode: bool,
    pub(super) dataset_action: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum DatasetRecordingAction {
    Enqueue,
    Flush,
    Discard,
}

impl DatasetRecordingAction {
    fn parse(value: &str) -> Result<Self, LiveFailure> {
        match value {
            ACTION_ENQUEUE => Ok(Self::Enqueue),
            ACTION_FLUSH => Ok(Self::Flush),
            ACTION_DISCARD => Ok(Self::Discard),
            _ => Err(LiveFailure::diagnostic(
                "SXB-DATASET-ACTION",
                format!("unsupported market dataset action {value}"),
            )),
        }
    }

    const fn requires_recording(self) -> bool {
        matches!(self, Self::Enqueue | Self::Flush)
    }
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct RecordMarketDatasetResult {
    pub(super) schema_version: u32,
    pub(super) outcome: &'static str,
    pub(super) already_recorded: bool,
    pub(super) dataset_root: String,
    pub(super) manifest_path: String,
    pub(super) observation_path: String,
    pub(super) generation_id: String,
    pub(super) day_id: u64,
    pub(super) tick: u64,
    pub(super) record_count: u64,
    pub(super) observation_bytes: u64,
    pub(super) manifest_written: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MarketDatasetDocument {
    schema_version: u32,
    dataset: &'static str,
    // 训练标签完全由价格内核生成；把模型版本写进每个观察文件和清单，后续升级时可拒绝
    // 把不同动力学规则下采集的样本混入同一份训练集，而不是靠日期或人工记忆区分。
    market_model_version: &'static str,
    recorded_at: String,
    generation_id: String,
    day_id: u64,
    tick: u64,
    records: Vec<MarketDatasetRecord>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MarketDatasetRecord {
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    tick: u64,
    snapshot_hash: String,
    day_state_hash: String,
    impact_state_hash: String,
    state_version: u64,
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
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    instrument_status: String,
    availability: String,
    participant_open_input_id: String,
    participant_liquidity_input_id: String,
    previous_clean_mark_raw: i64,
    recent_clean_marks: Vec<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    company_fundamentals: Option<MarketDatasetCompanyFundamentals>,
    #[serde(skip_serializing_if = "Option::is_none")]
    participant: Option<MarketDatasetParticipant>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MarketDatasetCompanyFundamentals {
    company_id: String,
    faction_id: String,
    normalized_sector: String,
    aggregation_kind: String,
    listed: bool,
    market_existence: String,
    observation_quality: String,
    history_maturity: String,
    ownership_review: String,
    instrument_lifecycle: String,
    lifecycle_version: u64,
    valid_observation_windows: u64,
    coverage_ppm: i64,
    economic_flow_proxy: i64,
    asset_proxy: i64,
    covered_market_ids: Vec<String>,
    missing_market_ids: Vec<String>,
    market_exposures: Vec<MarketDatasetCompanyMarketExposure>,
    faction_company_count: u64,
    faction_market_count: u64,
    faction_economic_flow_proxy: i64,
    faction_asset_proxy: i64,
    sector_company_count: u64,
    sector_economic_flow_proxy: i64,
    sector_asset_proxy: i64,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MarketDatasetCompanyMarketExposure {
    market_id: String,
    market_instance_id: String,
    owner_faction_id: String,
    normalized_sector: String,
    economic_flow_proxy: i64,
    asset_proxy: i64,
    coverage_ppm: i64,
    active_economy: bool,
    market_generation: u64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MarketDatasetParticipant {
    context_hash: String,
    open_input_id: String,
    seed: i64,
    instrument_spec_hash: String,
    config_hash: String,
    previous_day_summary_hash: String,
    participant_state_hash: String,
    participant_policy_version: u64,
    participant_model_version: String,
    flow_state_hash: String,
    flow_policy_hash: String,
    retail_attention_ppm: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    institution_target_exposure_ppm: i64,
    institution_rebalance_rate_ppm: i64,
    faction_budget_units: i64,
    faction_strategic_target_ppm: i64,
    faction_strategic_pressure_bps: i64,
    external_savings_rate_ppm: i64,
    external_withdrawal_rate_ppm: i64,
    retail_activity_delta_ppm: i64,
    institution_activity_delta_ppm: i64,
    faction_activity_delta_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    external_flow_pressure_bps: i64,
    /// 日初 tick 0 按当前状态和公开事件重算的零售实现流（ppm）。
    retail_flow_ppm: i64,
    /// 日初 tick 0 的机构实现流（ppm）。
    institution_flow_ppm: i64,
    /// 日初 tick 0 的势力实现流（ppm）；无势力激活时为精确 0，无法精确重建时为
    /// `null`，不得用提交后缩量快照伪造生产开盘压力。
    faction_flow_ppm: Option<i64>,
    /// 三类实现流加权并受策略上限约束后的净资金压力（bps 原始单位）；依赖势力
    /// 实现流分母时与 `faction_flow_ppm` 一起置空。
    flow_pressure_bps: Option<i64>,
    attention_ppm: i64,
    liquidity_stress_ppm: i64,
    borrow_supply_hint_units: i64,
    data_quality: String,
    source_signals: Vec<MarketDatasetSignal>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MarketDatasetSignal {
    kind: String,
    source_id: String,
    source_hash: String,
    source_day: u64,
    market_id: String,
    faction_id: String,
    related_commodity_id: String,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    confidence_ppm: i64,
    source_weight_ppm: i64,
    effective_pressure_delta_bps: i64,
    expires_after_days: i32,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MarketDatasetManifest {
    schema_version: u32,
    dataset: &'static str,
    market_model_version: &'static str,
    created_at: String,
    format: &'static str,
    records: &'static str,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct TrainingArchiveManifest {
    schema_version: u32,
    format: &'static str,
    dataset_scope_id: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyDisruptionDatasetDocument {
    schema_version: u32,
    dataset: &'static str,
    // 公司停产数据同样引用 cleanMark 标签；记录同一价格模型版本，避免旧内核价格样本
    // 与新版长期周期样本拼接后污染估值训练。
    market_model_version: &'static str,
    recorded_at: String,
    generation_id: String,
    day_id: u64,
    tick: u64,
    records: Vec<CompanyDisruptionDatasetRecord>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyDisruptionDatasetRecord {
    company_id: String,
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    tick: u64,
    monthly_operating_income_raw: i64,
    remaining_disruption_days: Option<i64>,
    remaining_disruption_days_milli: Option<i64>,
    elapsed_observation_days: Option<i64>,
    permanent_damage_cost_raw: Option<i64>,
    restart_cost_raw: Option<i64>,
    clean_mark_raw: Option<i64>,
    company_state_hash: String,
    shutdown_baseline_state_hash: Option<String>,
    last_valid_observation_day: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    market_snapshot_hash: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    market_previous_day_summary_hash: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyDisruptionDatasetManifest {
    schema_version: u32,
    dataset: &'static str,
    market_model_version: &'static str,
    created_at: String,
    format: &'static str,
    records: &'static str,
}

struct AggregatedFacilityMetrics {
    remaining_disruption_days_milli: Option<i64>,
    permanent_damage_cost_raw: Option<i64>,
    restart_cost_raw: Option<i64>,
}

#[derive(Clone, Copy)]
struct CompanyMarketObservationLink<'a> {
    clean_mark_raw: i64,
    snapshot_hash: &'a str,
    previous_day_summary_hash: Option<&'a str>,
}

pub(crate) fn op_158_record_market_dataset_live_typed(
    handle_id: u64,
    request: RecordMarketDatasetRequest,
) -> Result<(Observation, &'static str, RecordMarketDatasetResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        validate_request(&request, &observation)?;
        let action = DatasetRecordingAction::parse(&request.dataset_action)?;
        if action.requires_recording() && !request.developer_mode {
            return Err(LiveFailure::diagnostic(
                "SXB-DATASET-DISABLED",
                "market dataset recording requires developerMode",
            ));
        }
        // DISCARD 只清理内存队列，不依赖 common 路径是否仍可解析；ENQUEUE/FLUSH 才校验落盘根。
        let dataset_scope_root = if action == DatasetRecordingAction::Discard {
            PathBuf::new()
        } else {
            validate_dataset_scope_root(&request.common_root)?
        };
        let dataset_root = dataset_root(&dataset_scope_root);
        let manifest_path = dataset_root.join(MANIFEST_FILE);
        match action {
            DatasetRecordingAction::Enqueue => {
                let capture = DatasetWriteCapture {
                    observation: observation.clone(),
                    market: entry.committed.market.clone(),
                    company_day: entry.committed.company_day.clone(),
                };
                let record_count = capture.market.clock().lanes().markets().len();
                let queued_outcome = enqueue_pending_dataset_write(handle_id, capture)?;
                let queued_result = result(
                    &observation,
                    &DatasetPaths {
                        dataset_root: &dataset_root,
                        manifest_path: &manifest_path,
                        // 入队阶段不序列化观察；实际内容寻址路径要等到保存成功批量落盘时才能确定。
                        observation_path: &manifest_path,
                    },
                    DatasetWriteSummary {
                        outcome: queued_outcome,
                        already_recorded: false,
                        record_count,
                        observation_bytes: 0,
                        manifest_written: false,
                    },
                )?;
                Ok((observation, STATUS_PROJECTED, queued_result))
            }
            DatasetRecordingAction::Flush => {
                if dataset_scope_root.exists() && !dataset_scope_root.is_dir() {
                    return Err(write_failure(
                        "dataset scope root is not a directory",
                        &dataset_scope_root,
                        io::Error::new(
                            io::ErrorKind::NotADirectory,
                            "dataset scope root is not a directory",
                        ),
                    ));
                }
                let flushed =
                    flush_pending_dataset_writes(handle_id, &dataset_scope_root, &observation)?;
                Ok((observation, STATUS_PROJECTED, flushed))
            }
            DatasetRecordingAction::Discard => {
                let _ = discard_pending_dataset_writes(handle_id);
                let discarded = result(
                    &observation,
                    &DatasetPaths {
                        dataset_root: &dataset_root,
                        manifest_path: &manifest_path,
                        observation_path: &manifest_path,
                    },
                    DatasetWriteSummary {
                        outcome: STATUS_DISCARDED,
                        already_recorded: false,
                        record_count: 0,
                        observation_bytes: 0,
                        manifest_written: false,
                    },
                )?;
                Ok((observation, STATUS_PROJECTED, discarded))
            }
        }
    })
}

struct DatasetWriteCapture {
    // 观察时刻的 committed 快照只读共享；序列化与写盘延迟到游戏保存成功回调。
    observation: Observation,
    market: Arc<LiveMarketStateV1>,
    company_day: Option<Arc<super::SharedCompanyDayDomain>>,
}

struct PendingDatasetWrite {
    // handle 是未保存观察的会话边界；句柄关闭时必须整批丢弃，不能泄漏到下一次读档。
    handle_id: u64,
    capture: DatasetWriteCapture,
}

struct PendingDatasetState {
    pending: VecDeque<PendingDatasetWrite>,
    // 发现不可覆盖的已落盘冲突后封锁本 handle 的后续采集，直到会话关闭或显式丢弃。
    blocked_handles: BTreeSet<u64>,
}

// 训练数据按战役作用域写入独立共享归档，但只在游戏保存成功回调中落盘。这里只保存本次会话
// 尚未落盘的观察：保存失败或退出未保存时不写盘，句柄关闭时整批丢弃；成功保存时追加到当前
// 战役归档，因此自动/手动存档、另存为和覆盖旧档共享同一份历史，删除任一存档槽也不会误删。
static PENDING_DATASET_WRITES: OnceLock<Mutex<PendingDatasetState>> = OnceLock::new();

fn pending_dataset_writes() -> &'static Mutex<PendingDatasetState> {
    PENDING_DATASET_WRITES.get_or_init(|| {
        Mutex::new(PendingDatasetState {
            pending: VecDeque::new(),
            blocked_handles: BTreeSet::new(),
        })
    })
}

fn lock_pending_dataset_writes() -> std::sync::MutexGuard<'static, PendingDatasetState> {
    pending_dataset_writes()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn enqueue_pending_dataset_write(
    handle_id: u64,
    capture: DatasetWriteCapture,
) -> Result<&'static str, LiveFailure> {
    enqueue_pending_dataset_write_with_limit(
        handle_id,
        capture,
        MAX_PENDING_DATASET_OBSERVATIONS_PER_HANDLE_V1,
    )
}

fn enqueue_pending_dataset_write_with_limit(
    handle_id: u64,
    capture: DatasetWriteCapture,
    pending_limit: usize,
) -> Result<&'static str, LiveFailure> {
    // 每个回合只允许一条 generation/day/tick 观察；重复推进不增加副本，这里也不触碰磁盘。
    let mut state = lock_pending_dataset_writes();
    if state.blocked_handles.contains(&handle_id) {
        // 已确认内容指纹文件损坏或清单损坏的 handle 永久停止采集，避免覆盖证据；待写队列已清空。
        return Ok(STATUS_SKIPPED);
    }
    if let Some(existing) = state.pending.iter().find(|entry| {
        entry.handle_id == handle_id
            && entry.capture.observation.generation == capture.observation.generation
            && entry.capture.observation.day_id == capture.observation.day_id
            && entry.capture.observation.tick == capture.observation.tick
    }) {
        if existing.capture.observation.sequence == capture.observation.sequence {
            // 同一 handle、generation/day/tick 且 sequence 相同是幂等重放，不追加第二份大对象。
            return Ok(STATUS_QUEUED);
        }
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-CONFLICT",
            "another pending observation uses the same generation/day/tick",
        ));
    }
    let mut trimmed = false;
    if pending_limit == 0 {
        // 纯防御：零窗口不得吞掉输入但不报错，明确返回 SKIPPED；生产常量始终大于零。
        return Ok(STATUS_SKIPPED);
    }
    while state
        .pending
        .iter()
        .filter(|entry| entry.handle_id == handle_id)
        .count()
        >= pending_limit
    {
        // 仅对当前 handle 淘汰最旧项，保留最近一段连续观察，避免长期不保存导致内存无界增长。
        let Some(oldest_index) = state
            .pending
            .iter()
            .position(|entry| entry.handle_id == handle_id)
        else {
            break;
        };
        state.pending.remove(oldest_index);
        trimmed = true;
    }
    state
        .pending
        .push_back(PendingDatasetWrite { handle_id, capture });
    Ok(if trimmed {
        STATUS_QUEUED_TRIMMED
    } else {
        STATUS_QUEUED
    })
}

fn take_pending_dataset_writes(handle_id: u64) -> Vec<DatasetWriteCapture> {
    // 只摘取当前句柄的训练观察，其他运行中或等待恢复的 handle 不受影响。
    let mut state = lock_pending_dataset_writes();
    let mut remaining = VecDeque::with_capacity(state.pending.len());
    let mut selected = Vec::new();
    while let Some(entry) = state.pending.pop_front() {
        if entry.handle_id == handle_id {
            selected.push(entry.capture);
        } else {
            remaining.push_back(entry);
        }
    }
    state.pending = remaining;
    selected
}

fn requeue_pending_dataset_writes(handle_id: u64, mut captures: Vec<DatasetWriteCapture>) {
    // 写入中途失败时把失败项和其后未处理项按原顺序放回队首，供下一次游戏保存重试。
    let mut state = lock_pending_dataset_writes();
    for capture in captures.drain(..).rev() {
        state
            .pending
            .push_front(PendingDatasetWrite { handle_id, capture });
    }
}

pub(crate) fn discard_pending_dataset_writes(handle_id: u64) -> usize {
    // 关闭会话、关闭采集开关或显式丢弃只清理内存；已落盘文件由玩家自行删除。
    let mut state = lock_pending_dataset_writes();
    let before = state.pending.len();
    state.pending.retain(|entry| entry.handle_id != handle_id);
    state.blocked_handles.remove(&handle_id);
    before.saturating_sub(state.pending.len())
}

#[cfg(test)]
fn pending_dataset_write_count(handle_id: u64) -> usize {
    lock_pending_dataset_writes()
        .pending
        .iter()
        .filter(|entry| entry.handle_id == handle_id)
        .count()
}

fn block_diverged_dataset_handle(handle_id: u64) {
    let mut state = lock_pending_dataset_writes();
    state.pending.retain(|entry| entry.handle_id != handle_id);
    state.blocked_handles.insert(handle_id);
}

fn permanent_dataset_failure(code: &str) -> bool {
    matches!(
        code,
        "SXB-DATASET-CONFLICT"
            | "SXB-DISRUPTION-DATASET-CONFLICT"
            | "SXB-DATASET-MANIFEST"
            | "SXB-DISRUPTION-DATASET-MANIFEST"
            | "SXB-DATASET-SERIALIZE"
            | "SXB-DISRUPTION-DATASET-SERIALIZE"
            | "SXB-DATASET-OVERFLOW"
            | "SXB-DISRUPTION-DATASET-OVERFLOW"
    )
}

fn flush_pending_dataset_writes(
    handle_id: u64,
    dataset_scope_root: &Path,
    observation: &Observation,
) -> Result<RecordMarketDatasetResult, LiveFailure> {
    // 仅在游戏保存成功回调中同步执行，用保存停顿承担整批序列化，不在每日推进线程上写文件。
    let dataset_root = dataset_root(dataset_scope_root);
    let manifest_path = dataset_root.join(MANIFEST_FILE);
    let pending = take_pending_dataset_writes(handle_id);
    if pending.is_empty() {
        return result(
            observation,
            &DatasetPaths {
                dataset_root: &dataset_root,
                manifest_path: &manifest_path,
                observation_path: &manifest_path,
            },
            DatasetWriteSummary {
                outcome: STATUS_EMPTY,
                already_recorded: false,
                record_count: 0,
                observation_bytes: 0,
                manifest_written: false,
            },
        );
    }
    let recorded_at = format_rfc3339_millis(now_unix_millis());
    let mut captures = pending.into_iter();
    let mut record_count = 0_u64;
    let mut observation_bytes = 0_u64;
    let mut manifest_written = false;
    let mut all_already_recorded = true;
    let mut last_observation_path = manifest_path.clone();
    while let Some(capture) = captures.next() {
        match execute_dataset_job(&capture, dataset_scope_root, &recorded_at) {
            Ok(written) => {
                record_count = record_count
                    .checked_add(written.record_count)
                    .ok_or_else(|| {
                        LiveFailure::diagnostic(
                            "SXB-DATASET-OVERFLOW",
                            "flushed record count exceeds u64",
                        )
                    })?;
                observation_bytes = observation_bytes
                    .checked_add(written.observation_bytes)
                    .ok_or_else(|| {
                        LiveFailure::diagnostic(
                            "SXB-DATASET-OVERFLOW",
                            "flushed observation bytes exceed u64",
                        )
                    })?;
                manifest_written |= written.manifest_written;
                all_already_recorded &= written.already_recorded;
                last_observation_path = PathBuf::from(written.observation_path);
            }
            Err(failure) => {
                if permanent_dataset_failure(failure.code) {
                    // 同一内容指纹文件被外部改坏，或归档/数据集 manifest 已损坏：
                    // 整体丢弃本 handle 的待写队列并封锁后续采集，防止覆盖证据或每次保存无限重试。
                    block_diverged_dataset_handle(handle_id);
                    return Err(failure);
                }
                // 可恢复的磁盘/权限错误保留失败项及剩余项，下一次游戏保存按原顺序继续重试。
                let mut remaining = Vec::with_capacity(captures.len().saturating_add(1));
                remaining.push(capture);
                remaining.extend(captures);
                requeue_pending_dataset_writes(handle_id, remaining);
                return Err(failure);
            }
        }
    }
    result(
        observation,
        &DatasetPaths {
            dataset_root: &dataset_root,
            manifest_path: &manifest_path,
            observation_path: &last_observation_path,
        },
        DatasetWriteSummary {
            outcome: STATUS_FLUSHED,
            already_recorded: all_already_recorded,
            record_count: usize::try_from(record_count).map_err(|_| {
                LiveFailure::diagnostic(
                    "SXB-DATASET-OVERFLOW",
                    "flushed record count exceeds usize",
                )
            })?,
            observation_bytes,
            manifest_written,
        },
    )
}

fn execute_dataset_job(
    capture: &DatasetWriteCapture,
    dataset_scope_root: &Path,
    recorded_at: &str,
) -> Result<RecordMarketDatasetResult, LiveFailure> {
    let dataset_root = dataset_root(dataset_scope_root);
    let manifest_path = dataset_root.join(MANIFEST_FILE);
    let document = build_document(
        &capture.market,
        capture.company_day.as_deref(),
        &capture.observation,
        recorded_at,
    )?;
    let fingerprint = document_fingerprint(&document, "SXB-DATASET-SERIALIZE")?;
    let observation_path = observation_path(&dataset_root, &capture.observation, &fingerprint);
    ensure_archive_manifest(dataset_scope_root)?;
    fs::create_dir_all(&dataset_root)
        .map_err(|error| write_failure("create dataset directory", &dataset_root, error))?;
    if observation_path.exists() {
        let existing_bytes = validate_existing_document(&observation_path, &document)?;
        let manifest_written = ensure_manifest(&manifest_path, recorded_at)?;
        record_company_disruption_dataset(
            &capture.market,
            capture.company_day.as_deref(),
            &capture.observation,
            dataset_scope_root,
            recorded_at,
        )?;
        return result(
            &capture.observation,
            &DatasetPaths {
                dataset_root: &dataset_root,
                manifest_path: &manifest_path,
                observation_path: &observation_path,
            },
            DatasetWriteSummary {
                outcome: STATUS_ALREADY_RECORDED,
                already_recorded: true,
                record_count: document.records.len(),
                observation_bytes: existing_bytes,
                manifest_written,
            },
        );
    }
    let document_bytes = serde_json::to_vec(&document)
        .map_err(|error| LiveFailure::diagnostic("SXB-DATASET-SERIALIZE", error.to_string()))?;
    let manifest_written = ensure_manifest(&manifest_path, recorded_at)?;
    let created = write_new_atomic(&observation_path, &document_bytes)
        .map_err(|error| write_failure("write observation", &observation_path, error))?;
    let observation_bytes = if created {
        u64::try_from(document_bytes.len()).map_err(|_| {
            LiveFailure::diagnostic("SXB-DATASET-OVERFLOW", "observation bytes exceed u64")
        })?
    } else {
        validate_existing_document(&observation_path, &document)?
    };
    let already_recorded = !created;
    record_company_disruption_dataset(
        &capture.market,
        capture.company_day.as_deref(),
        &capture.observation,
        dataset_scope_root,
        recorded_at,
    )?;
    result(
        &capture.observation,
        &DatasetPaths {
            dataset_root: &dataset_root,
            manifest_path: &manifest_path,
            observation_path: &observation_path,
        },
        DatasetWriteSummary {
            outcome: if already_recorded {
                STATUS_ALREADY_RECORDED
            } else {
                STATUS_RECORDED
            },
            already_recorded,
            record_count: document.records.len(),
            observation_bytes,
            manifest_written,
        },
    )
}

fn record_company_disruption_dataset(
    market_state: &LiveMarketStateV1,
    company_day: Option<&super::SharedCompanyDayDomain>,
    observation: &Observation,
    dataset_scope_root: &Path,
    recorded_at: &str,
) -> Result<(), LiveFailure> {
    let Some(shared) = company_day else {
        return Ok(());
    };
    if shared.domain.lifecycle().state_values().next().is_none() {
        return Ok(());
    }
    let market = market_state.view();
    let mut market_links = BTreeMap::new();
    for (instrument_id, lane) in market.clock().lanes().markets() {
        market_links.insert(
            instrument_id.as_str(),
            CompanyMarketObservationLink {
                clean_mark_raw: lane.snapshot().clean_mark().raw(),
                snapshot_hash: lane.snapshot().snapshot_hash(),
                previous_day_summary_hash: lane
                    .participant_context()
                    .and_then(|context| context.open_input().previous_day_summary_hash.as_deref()),
            },
        );
    }
    let document =
        build_company_disruption_document(observation, shared, &market_links, recorded_at)?;
    let dataset_root = dataset_scope_root.join(COMPANY_DISRUPTION_DATASET_RELATIVE_ROOT);
    let manifest_path = dataset_root.join(MANIFEST_FILE);
    let fingerprint = document_fingerprint(&document, "SXB-DISRUPTION-DATASET-SERIALIZE")?;
    let observation_path = observation_path(&dataset_root, observation, &fingerprint);
    fs::create_dir_all(&dataset_root).map_err(|error| {
        write_failure("create disruption dataset directory", &dataset_root, error)
    })?;
    if observation_path.exists() {
        validate_existing_company_document(&observation_path, &document)?;
        ensure_company_manifest(&manifest_path, recorded_at)?;
        return Ok(());
    }
    let document_bytes = serde_json::to_vec(&document).map_err(|error| {
        LiveFailure::diagnostic("SXB-DISRUPTION-DATASET-SERIALIZE", error.to_string())
    })?;
    ensure_company_manifest(&manifest_path, recorded_at)?;
    let created = write_new_atomic(&observation_path, &document_bytes)
        .map_err(|error| write_failure("write disruption observation", &observation_path, error))?;
    if !created {
        validate_existing_company_document(&observation_path, &document)?;
    }
    Ok(())
}

fn build_company_disruption_document(
    observation: &Observation,
    shared: &super::SharedCompanyDayDomain,
    market_links: &BTreeMap<&str, CompanyMarketObservationLink<'_>>,
    recorded_at: &str,
) -> Result<CompanyDisruptionDatasetDocument, LiveFailure> {
    let baseline = shared.domain.shutdown_baseline();
    let lifecycle = shared.domain.lifecycle();
    let baseline_state_hash = if baseline.is_empty() {
        None
    } else {
        Some(baseline.state_hash().to_owned())
    };
    let elapsed_observation_days = if baseline.is_empty() || baseline.last_game_day() < 0 {
        None
    } else {
        let last_game_day = u64::try_from(baseline.last_game_day()).map_err(|_| {
            LiveFailure::diagnostic(
                "SXB-DISRUPTION-DATASET-OVERFLOW",
                "shutdown baseline day exceeds u64",
            )
        })?;
        let elapsed = observation.day_id.saturating_sub(last_game_day);
        Some(i64::try_from(elapsed).map_err(|_| {
            LiveFailure::diagnostic(
                "SXB-DISRUPTION-DATASET-OVERFLOW",
                "elapsed observation days exceed i64",
            )
        })?)
    };
    let mut records = Vec::new();
    for state in lifecycle.state_values() {
        let company_id = state.identity().company_id().to_owned();
        let instrument_id = super::host_view::company_instrument_id(&company_id);
        let monthly_operating_income_raw =
            i64::try_from(state.economic_flow_proxy()).map_err(|_| {
                LiveFailure::diagnostic(
                    "SXB-DISRUPTION-DATASET-OVERFLOW",
                    "company economic flow proxy exceeds i64",
                )
            })?;
        let metrics = aggregate_facility_metrics(baseline, state.covered_market_ids())?;
        let remaining_milli = metrics.remaining_disruption_days_milli;
        let permanent_damage = metrics.permanent_damage_cost_raw;
        let restart_cost = metrics.restart_cost_raw;
        let remaining_disruption_days = match remaining_milli {
            Some(value) => Some(
                value
                    .checked_add(999)
                    .and_then(|value| value.checked_div(1000))
                    .ok_or_else(|| {
                        LiveFailure::diagnostic(
                            "SXB-DISRUPTION-DATASET-OVERFLOW",
                            "remaining disruption days overflow",
                        )
                    })?,
            ),
            None => None,
        };
        let last_valid = state.last_valid_observation_game_day();
        let market_link = market_links.get(instrument_id.as_str()).copied();
        records.push(CompanyDisruptionDatasetRecord {
            company_id,
            instrument_id: instrument_id.clone(),
            generation_id: observation.generation.clone(),
            day_id: observation.day_id,
            tick: observation.tick,
            monthly_operating_income_raw,
            remaining_disruption_days,
            remaining_disruption_days_milli: remaining_milli,
            elapsed_observation_days,
            permanent_damage_cost_raw: permanent_damage,
            restart_cost_raw: restart_cost,
            clean_mark_raw: market_link.map(|link| link.clean_mark_raw),
            company_state_hash: state.state_hash().to_owned(),
            shutdown_baseline_state_hash: baseline_state_hash.clone(),
            last_valid_observation_day: (last_valid >= 0).then_some(last_valid),
            market_snapshot_hash: market_link.map(|link| link.snapshot_hash.to_owned()),
            market_previous_day_summary_hash: market_link
                .and_then(|link| link.previous_day_summary_hash)
                .map(str::to_owned),
        });
    }
    records.sort_by(|left, right| left.company_id.cmp(&right.company_id));
    Ok(CompanyDisruptionDatasetDocument {
        schema_version: SCHEMA_VERSION,
        dataset: COMPANY_DISRUPTION_DATASET_ID,
        market_model_version: MARKET_WAVE_MODEL_VERSION,
        recorded_at: recorded_at.to_owned(),
        generation_id: observation.generation.clone(),
        day_id: observation.day_id,
        tick: observation.tick,
        records,
    })
}

fn aggregate_facility_metrics(
    baseline: &IndustryDisruptionLedgerSnapshotV1,
    covered_market_ids: &[String],
) -> Result<AggregatedFacilityMetrics, LiveFailure> {
    let mut matched = false;
    let mut remaining_sum = 0i64;
    let mut remaining_complete = true;
    let mut permanent_sum = 0i64;
    let mut permanent_complete = true;
    let mut restart_sum = 0i64;
    let mut restart_complete = true;
    for facility in baseline.facilities() {
        let Some((market_id, _)) = facility.facility_id().split_once(':') else {
            continue;
        };
        if !covered_market_ids.iter().any(|value| value == market_id) {
            continue;
        }
        matched = true;
        match facility.remaining_disrupted_days_milli() {
            Some(value) => {
                remaining_sum = remaining_sum.checked_add(value).ok_or_else(|| {
                    LiveFailure::diagnostic(
                        "SXB-DISRUPTION-DATASET-OVERFLOW",
                        "remaining disruption days sum overflow",
                    )
                })?;
            }
            None => remaining_complete = false,
        }
        match facility.permanent_damage_minor_units() {
            Some(value) => {
                permanent_sum = permanent_sum.checked_add(value).ok_or_else(|| {
                    LiveFailure::diagnostic(
                        "SXB-DISRUPTION-DATASET-OVERFLOW",
                        "permanent damage sum overflow",
                    )
                })?;
            }
            None => permanent_complete = false,
        }
        match facility.restart_cost_minor_units() {
            Some(value) => {
                restart_sum = restart_sum.checked_add(value).ok_or_else(|| {
                    LiveFailure::diagnostic(
                        "SXB-DISRUPTION-DATASET-OVERFLOW",
                        "restart cost sum overflow",
                    )
                })?;
            }
            None => restart_complete = false,
        }
    }
    if !matched {
        return Ok(AggregatedFacilityMetrics {
            remaining_disruption_days_milli: None,
            permanent_damage_cost_raw: None,
            restart_cost_raw: None,
        });
    }
    Ok(AggregatedFacilityMetrics {
        remaining_disruption_days_milli: remaining_complete.then_some(remaining_sum),
        permanent_damage_cost_raw: permanent_complete.then_some(permanent_sum),
        restart_cost_raw: restart_complete.then_some(restart_sum),
    })
}

fn ensure_company_manifest(path: &Path, created_at: &str) -> Result<bool, LiveFailure> {
    if path.exists() {
        validate_company_manifest(path)?;
        return Ok(false);
    }
    let manifest = CompanyDisruptionDatasetManifest {
        schema_version: SCHEMA_VERSION,
        dataset: COMPANY_DISRUPTION_DATASET_ID,
        market_model_version: MARKET_WAVE_MODEL_VERSION,
        created_at: created_at.to_owned(),
        format: MANIFEST_FORMAT,
        records: COMPANY_MANIFEST_RECORDS,
    };
    let bytes = serde_json::to_vec(&manifest).map_err(|error| {
        LiveFailure::diagnostic("SXB-DISRUPTION-DATASET-SERIALIZE", error.to_string())
    })?;
    let created = write_new_atomic(path, &bytes)
        .map_err(|error| write_failure("write disruption manifest", path, error))?;
    if !created {
        validate_company_manifest(path)?;
    }
    Ok(created)
}

fn validate_company_manifest(path: &Path) -> Result<(), LiveFailure> {
    let bytes = fs::read(path).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-MANIFEST",
            format!("read manifest: {error}"),
        )
    })?;
    let value: Value = serde_json::from_slice(&bytes).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-MANIFEST",
            format!("parse manifest: {error}"),
        )
    })?;
    let object = value.as_object().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-MANIFEST",
            "manifest is not a JSON object",
        )
    })?;
    if object.get("schemaVersion").and_then(Value::as_u64) != Some(u64::from(SCHEMA_VERSION))
        || object.get("dataset").and_then(Value::as_str) != Some(COMPANY_DISRUPTION_DATASET_ID)
        || object.get("marketModelVersion").and_then(Value::as_str)
            != Some(MARKET_WAVE_MODEL_VERSION)
        || object.get("createdAt").and_then(Value::as_str).is_none()
        || object.get("format").and_then(Value::as_str) != Some(MANIFEST_FORMAT)
        || object.get("records").and_then(Value::as_str) != Some(COMPANY_MANIFEST_RECORDS)
    {
        return Err(LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-MANIFEST",
            "manifest fields do not match company-disruption-observation-v1",
        ));
    }
    Ok(())
}

fn validate_existing_company_document(
    path: &Path,
    expected: &CompanyDisruptionDatasetDocument,
) -> Result<(), LiveFailure> {
    let bytes = fs::read(path).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-READ",
            format!("read observation: {error}"),
        )
    })?;
    let mut existing: Value = serde_json::from_slice(&bytes).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-CONFLICT",
            format!("parse observation: {error}"),
        )
    })?;
    let existing_object = existing.as_object_mut().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-CONFLICT",
            "observation is not a JSON object",
        )
    })?;
    if !matches!(existing_object.remove("recordedAt"), Some(Value::String(_))) {
        return Err(LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-CONFLICT",
            "existing observation has no recordedAt",
        ));
    }
    let mut expected_value = serde_json::to_value(expected).map_err(|error| {
        LiveFailure::diagnostic("SXB-DISRUPTION-DATASET-SERIALIZE", error.to_string())
    })?;
    let expected_object = expected_value.as_object_mut().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-SERIALIZE",
            "expected document is not an object",
        )
    })?;
    expected_object.remove("recordedAt");
    if existing != expected_value {
        return Err(LiveFailure::diagnostic(
            "SXB-DISRUPTION-DATASET-CONFLICT",
            "existing observation differs from committed handle state",
        ));
    }
    Ok(())
}

fn validate_request(
    request: &RecordMarketDatasetRequest,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-SCHEMA",
            "market dataset schemaVersion must be 1",
        ));
    }
    if request.expected_generation != observation.generation
        || request.expected_sequence != observation.sequence
        || request.expected_day_id != observation.day_id
        || request.expected_tick != observation.tick
    {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-FENCE",
            "market dataset request does not match committed handle observation",
        ));
    }
    Ok(())
}

fn validate_dataset_scope_root(value: &str) -> Result<PathBuf, LiveFailure> {
    // ABI158 的线字段名仍是 commonRoot；当前语义是 Java 已解析好的当前战役共享归档根。
    if value.trim().is_empty() || value.contains('\0') {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-ROOT",
            "datasetScopeRoot must be a non-empty absolute path",
        ));
    }
    let path = PathBuf::from(value);
    if !path.is_absolute()
        || path
            .components()
            .any(|component| matches!(component, Component::ParentDir))
    {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-ROOT",
            "datasetScopeRoot must be an absolute path without parent traversal",
        ));
    }
    Ok(path)
}

fn dataset_root(dataset_scope_root: &Path) -> PathBuf {
    dataset_scope_root.join(DATASET_RELATIVE_ROOT)
}

fn observation_path(
    dataset_root: &Path,
    observation: &Observation,
    content_fingerprint: &str,
) -> PathBuf {
    dataset_root.join(format!(
        "observations-{}-{}-{}-{}.json",
        safe_token(&observation.generation),
        observation.day_id,
        observation.tick,
        content_fingerprint
    ))
}

/// 对除记录时间外的完整文档计算稳定内容指纹。
///
/// `recordedAt` 只表示这次保存尝试的时间；重载同一状态或复制归档会生成不同时间，
/// 不能让它产生重复文件。反过来，同一 generation/day/tick 下任何业务字段变化都会得到
/// 新指纹，从而保留回档重玩产生的另一条分支，而不是覆盖旧分支或因同名冲突停止录制。
fn document_fingerprint<T: Serialize>(
    document: &T,
    serialize_error_code: &'static str,
) -> Result<String, LiveFailure> {
    let mut value = serde_json::to_value(document)
        .map_err(|error| LiveFailure::diagnostic(serialize_error_code, error.to_string()))?;
    let object = value.as_object_mut().ok_or_else(|| {
        LiveFailure::diagnostic(serialize_error_code, "dataset document is not an object")
    })?;
    object.remove("recordedAt");
    // serde_json::Map 默认按 BTreeMap 排序键，因此同一 JSON 语义在任意平台得到相同字节。
    let canonical = serde_json::to_vec(&value)
        .map_err(|error| LiveFailure::diagnostic(serialize_error_code, error.to_string()))?;
    let digest = Sha256::digest(&canonical);
    let mut fingerprint = String::with_capacity(32);
    for byte in digest.iter().take(16) {
        use std::fmt::Write as _;
        let _ = write!(&mut fingerprint, "{byte:02x}");
    }
    Ok(fingerprint)
}

fn safe_token(value: &str) -> String {
    value
        .chars()
        .map(|character| {
            if character.is_ascii_alphanumeric() || character == '-' || character == '_' {
                character
            } else {
                '_'
            }
        })
        .collect()
}

fn build_document(
    market_state: &LiveMarketStateV1,
    company_day: Option<&super::SharedCompanyDayDomain>,
    observation: &Observation,
    recorded_at: &str,
) -> Result<MarketDatasetDocument, LiveFailure> {
    market_state.validate().map_err(|error| {
        LiveFailure::diagnostic("SXB-DATASET-MARKET", format!("committed market: {error}"))
    })?;
    let market = market_state.view();
    let previous_marks =
        super::host_snapshot::previous_clean_marks(market_state.price_history(), market);
    let recent_marks =
        super::host_snapshot::recent_clean_marks(market_state.price_history(), market);
    let company_fundamentals = match company_day {
        Some(shared) => build_company_fundamentals(shared.domain.lifecycle().state_values())?,
        None => BTreeMap::new(),
    };
    let mut records = Vec::with_capacity(market.clock().lanes().markets().len());
    for (instrument_id, lane) in market.clock().lanes().markets() {
        let snapshot = lane.snapshot();
        if snapshot.generation_id() != observation.generation
            || snapshot.day_id() != observation.day_id
            || snapshot.tick() != observation.tick
        {
            return Err(LiveFailure::diagnostic(
                "SXB-DATASET-FENCE",
                format!("market lane {instrument_id} differs from committed observation"),
            ));
        }
        records.push(build_market_record(
            instrument_id,
            lane,
            previous_marks
                .get(instrument_id)
                .copied()
                .unwrap_or(i64::MIN),
            recent_marks.get(instrument_id).cloned().unwrap_or_default(),
            lane.participant_context(),
            company_fundamentals.get(instrument_id).cloned(),
        )?);
    }
    Ok(MarketDatasetDocument {
        schema_version: SCHEMA_VERSION,
        dataset: DATASET_ID,
        market_model_version: MARKET_WAVE_MODEL_VERSION,
        recorded_at: recorded_at.to_owned(),
        generation_id: observation.generation.clone(),
        day_id: observation.day_id,
        tick: observation.tick,
        records,
    })
}

fn build_market_record(
    instrument_id: &str,
    state: &FillStagedCommitMarketStateV1,
    previous_clean_mark_raw: i64,
    recent_clean_marks: Vec<i64>,
    participant: Option<&ParticipantMarketContextV1>,
    company_fundamentals: Option<MarketDatasetCompanyFundamentals>,
) -> Result<MarketDatasetRecord, LiveFailure> {
    let snapshot = state.snapshot();
    let day_state = state.day_state();
    Ok(MarketDatasetRecord {
        instrument_id: instrument_id.to_owned(),
        generation_id: snapshot.generation_id().to_owned(),
        day_id: snapshot.day_id(),
        tick: snapshot.tick(),
        snapshot_hash: snapshot.snapshot_hash().to_owned(),
        day_state_hash: day_state.liquidity_day_state_hash().to_owned(),
        impact_state_hash: snapshot.impact_state_hash().to_owned(),
        state_version: snapshot.state_version(),
        clean_mark_raw: snapshot.clean_mark().raw(),
        bid_raw: snapshot.bid().raw(),
        ask_raw: snapshot.ask().raw(),
        spread_bps: snapshot.spread_bps().minor_units(),
        effective_spread_bps: snapshot.effective_spread_bps().minor_units(),
        lot_size_units: snapshot.lot_size_units().units(),
        base_volume_at_open_units: snapshot.base_volume_at_open().units(),
        tick_budget_units: snapshot.tick_budget().units(),
        daily_player_budget_units: snapshot.daily_player_budget().units(),
        daily_player_consumed_units: snapshot.daily_player_consumed().units(),
        permanent_impact_bps: snapshot.permanent_impact().minor_units(),
        inventory_pressure_bps: snapshot.inventory_pressure_bps().minor_units(),
        inventory_pressure_cap_bps: snapshot.inventory_pressure_cap_bps().minor_units(),
        instrument_status: state.instrument_status().persisted_name().to_owned(),
        availability: state.availability().persisted_name().to_owned(),
        participant_open_input_id: snapshot.participant_open_input_id().to_owned(),
        participant_liquidity_input_id: snapshot.participant_liquidity_input_id().to_owned(),
        previous_clean_mark_raw,
        recent_clean_marks,
        company_fundamentals,
        participant: participant
            .map(|context| {
                build_participant_record(context, snapshot.base_volume_at_open().units())
            })
            .transpose()?,
    })
}

#[derive(Default)]
struct DatasetFactionAggregate {
    company_count: u64,
    economic_flow_proxy: i64,
    asset_proxy: i64,
    market_ids: BTreeSet<String>,
}

#[derive(Default)]
struct DatasetSectorAggregate {
    company_count: u64,
    economic_flow_proxy: i64,
    asset_proxy: i64,
}

fn checked_u64_i64(value: u64, field: &str) -> Result<i64, LiveFailure> {
    i64::try_from(value).map_err(|_| {
        LiveFailure::diagnostic(
            "SXB-DATASET-COMPANY-OVERFLOW",
            format!("{field} exceeds i64"),
        )
    })
}

fn checked_add_i64(value: i64, delta: i64, field: &str) -> Result<i64, LiveFailure> {
    value.checked_add(delta).ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-DATASET-COMPANY-OVERFLOW",
            format!("{field} exceeds i64"),
        )
    })
}

fn checked_increment(value: u64, field: &str) -> Result<u64, LiveFailure> {
    value.checked_add(1).ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-DATASET-COMPANY-OVERFLOW",
            format!("{field} exceeds u64"),
        )
    })
}

fn build_company_fundamentals<'a>(
    states: impl Iterator<Item = &'a CompanyLifecycleStateV1>,
) -> Result<BTreeMap<String, MarketDatasetCompanyFundamentals>, LiveFailure> {
    let states = states.collect::<Vec<_>>();
    let mut faction_aggregates: BTreeMap<String, DatasetFactionAggregate> = BTreeMap::new();
    let mut sector_aggregates: BTreeMap<String, DatasetSectorAggregate> = BTreeMap::new();
    for state in &states {
        let identity = state.identity();
        let flow = checked_u64_i64(state.economic_flow_proxy(), "company economicFlowProxy")?;
        let assets = checked_u64_i64(state.asset_proxy(), "company assetProxy")?;
        let faction = faction_aggregates
            .entry(identity.faction_id().to_owned())
            .or_default();
        faction.company_count = checked_increment(faction.company_count, "faction company count")?;
        faction.economic_flow_proxy = checked_add_i64(
            faction.economic_flow_proxy,
            flow,
            "faction economicFlowProxy",
        )?;
        faction.asset_proxy = checked_add_i64(faction.asset_proxy, assets, "faction assetProxy")?;
        for market_id in state.covered_market_ids() {
            faction.market_ids.insert(market_id.clone());
        }
        let sector = sector_aggregates
            .entry(identity.normalized_sector().to_owned())
            .or_default();
        sector.company_count = checked_increment(sector.company_count, "sector company count")?;
        sector.economic_flow_proxy =
            checked_add_i64(sector.economic_flow_proxy, flow, "sector economicFlowProxy")?;
        sector.asset_proxy = checked_add_i64(sector.asset_proxy, assets, "sector assetProxy")?;
    }

    let mut result = BTreeMap::new();
    for state in states {
        let identity = state.identity();
        let faction = faction_aggregates
            .get(identity.faction_id())
            .ok_or_else(|| {
                LiveFailure::diagnostic(
                    "SXB-DATASET-COMPANY",
                    "faction aggregate disappeared during dataset build",
                )
            })?;
        let sector = sector_aggregates
            .get(identity.normalized_sector())
            .ok_or_else(|| {
                LiveFailure::diagnostic(
                    "SXB-DATASET-COMPANY",
                    "sector aggregate disappeared during dataset build",
                )
            })?;
        let mut market_exposures = Vec::with_capacity(state.market_observations().len());
        for observation in state.market_observations() {
            market_exposures.push(MarketDatasetCompanyMarketExposure {
                market_id: observation.market_id().to_owned(),
                market_instance_id: observation.market_instance_id().to_owned(),
                owner_faction_id: observation.owner_faction_id().unwrap_or("").to_owned(),
                normalized_sector: observation.normalized_sector().to_owned(),
                economic_flow_proxy: checked_u64_i64(
                    observation.economic_flow_proxy(),
                    "market exposure economicFlowProxy",
                )?,
                asset_proxy: checked_u64_i64(
                    observation.asset_proxy(),
                    "market exposure assetProxy",
                )?,
                coverage_ppm: observation.coverage().ppm(),
                active_economy: observation.active_economy(),
                market_generation: observation.market_generation(),
            });
        }
        let instrument_id = super::host_view::company_instrument_id(identity.company_id());
        result.insert(
            instrument_id,
            MarketDatasetCompanyFundamentals {
                company_id: identity.company_id().to_owned(),
                faction_id: identity.faction_id().to_owned(),
                normalized_sector: identity.normalized_sector().to_owned(),
                aggregation_kind: format!("{:?}", identity.aggregation_kind()),
                listed: state.listed(),
                market_existence: format!("{:?}", state.market_existence()),
                observation_quality: format!("{:?}", state.observation_quality()),
                history_maturity: format!("{:?}", state.history_maturity()),
                ownership_review: format!("{:?}", state.ownership_review()),
                instrument_lifecycle: format!("{:?}", state.instrument_lifecycle()),
                lifecycle_version: state.lifecycle_version(),
                valid_observation_windows: u64::from(state.valid_observation_windows()),
                coverage_ppm: state.coverage().ppm(),
                economic_flow_proxy: checked_u64_i64(
                    state.economic_flow_proxy(),
                    "company economicFlowProxy",
                )?,
                asset_proxy: checked_u64_i64(state.asset_proxy(), "company assetProxy")?,
                covered_market_ids: state.covered_market_ids().to_vec(),
                missing_market_ids: state.missing_market_ids().to_vec(),
                market_exposures,
                faction_company_count: faction.company_count,
                faction_market_count: u64::try_from(faction.market_ids.len()).map_err(|_| {
                    LiveFailure::diagnostic(
                        "SXB-DATASET-COMPANY-OVERFLOW",
                        "faction market count exceeds u64",
                    )
                })?,
                faction_economic_flow_proxy: faction.economic_flow_proxy,
                faction_asset_proxy: faction.asset_proxy,
                sector_company_count: sector.company_count,
                sector_economic_flow_proxy: sector.economic_flow_proxy,
                sector_asset_proxy: sector.asset_proxy,
            },
        );
    }
    Ok(result)
}

fn build_participant_record(
    context: &ParticipantMarketContextV1,
    synthetic_activity_units: i64,
) -> Result<MarketDatasetParticipant, LiveFailure> {
    let open = context.open_input();
    let state = context.flow_state();
    let policy = context.flow_policy();
    let event = (open.attention_ppm != 0
        || open.external_flow_pressure_bps != 0
        || open.faction_activity_delta_ppm != 0)
        .then_some(ParticipantFlowEventFactV1 {
            attention_delta_ppm: open.attention_ppm,
            pressure_delta_bps: open.external_flow_pressure_bps,
            faction_activation_ppm: open.faction_activity_delta_ppm,
        });
    let flow_metrics = project_participant_flow(&ParticipantFlowProjectionFactV1 {
        open: ParticipantFlowOpenFactV1 {
            input_hash: open.input_hash.clone(),
            instrument_id: open.instrument_id.clone(),
            day_id: i64::try_from(open.day_id).map_err(|_| {
                LiveFailure::diagnostic(
                    "SXB-DATASET-PARTICIPANT-FLOW",
                    "participant day id exceeds i64",
                )
            })?,
            retail_participation_ppm: open.retail_participation_ppm,
            institution_participation_ppm: open.institution_participation_ppm,
            faction_participation_ppm: open.faction_participation_ppm,
        },
        state: ParticipantFlowStateFactV1 {
            retail_attention_ppm: state.retail_attention_ppm,
            retail_sentiment_ppm: state.retail_sentiment_ppm,
            institution_valuation_gap_ppm: state.institution_valuation_gap_ppm,
            institution_target_exposure_ppm: state.institution_target_exposure_ppm,
            institution_rebalance_rate_ppm: state.institution_rebalance_rate_ppm,
            faction_budget_units: state.faction_budget_units,
            faction_strategic_target_ppm: state.faction_strategic_target_ppm,
            faction_strategic_pressure_bps: state.faction_strategic_pressure_bps,
        },
        policy: ParticipantFlowPolicyFactV1 {
            policy_hash: policy.policy_hash.clone(),
            retail_sentiment_weight_ppm: policy.retail_sentiment_weight_ppm,
            institution_rebalance_weight_ppm: policy.institution_rebalance_weight_ppm,
            faction_activation_weight_ppm: policy.faction_activation_weight_ppm,
            retail_pressure_weight_bps: policy.retail_pressure_weight_bps,
            institution_pressure_weight_bps: policy.institution_pressure_weight_bps,
            faction_pressure_weight_bps: policy.faction_pressure_weight_bps,
            pressure_cap_bps: policy.pressure_cap_bps,
            base_liquidity_stress_ppm: policy.base_liquidity_stress_ppm,
            retail_stress_weight_ppm: policy.retail_stress_weight_ppm,
            institution_stress_weight_ppm: policy.institution_stress_weight_ppm,
            faction_stress_weight_ppm: policy.faction_stress_weight_ppm,
            stress_cap_ppm: policy.stress_cap_ppm,
            institution_rebalance_rate_cap_ppm: policy.institution_rebalance_rate_cap_ppm,
            faction_budget_cap_units: policy.faction_budget_cap_units,
        },
        event,
        tick: 0,
        synthetic_activity_units,
    })
    .map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DATASET-PARTICIPANT-FLOW",
            format!(
                "participant flow projection failed: {}",
                error.diagnostic_code()
            ),
        )
    })?;
    // `project_participant_flow` 只有势力流使用 synthetic_activity 作为预算分母。
    // 生产 bootstrap 用流动性缩放前的原始活动量，而存档快照只保留参与者压力后的
    // 日预算，经过取整后不能无损反推。势力未激活时势力流恒为 0，与分母无关；
    // 一旦激活就只导出可精确复现的散户/机构流，并把依赖隐藏原始分母的势力流与
    // 总压力写为 null，避免训练集把重建值误标成当日真实开盘冲击。
    let faction_flow_reconstructible = open.faction_activity_delta_ppm == 0;
    let source_signals = context
        .source_signals()
        .iter()
        .map(build_signal_record)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(MarketDatasetParticipant {
        context_hash: context.context_hash().to_owned(),
        open_input_id: open.input_id.clone(),
        seed: open.seed,
        instrument_spec_hash: open.instrument_spec_hash.clone(),
        config_hash: open.config_hash.clone(),
        previous_day_summary_hash: open.previous_day_summary_hash.clone().unwrap_or_default(),
        participant_state_hash: open.participant_state_hash.clone(),
        participant_policy_version: policy.participant_policy_version,
        participant_model_version: state.participant_model_version.clone(),
        flow_state_hash: state.state_hash.clone(),
        flow_policy_hash: policy.policy_hash.clone(),
        retail_attention_ppm: state.retail_attention_ppm,
        retail_sentiment_ppm: state.retail_sentiment_ppm,
        institution_valuation_gap_ppm: state.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: state.institution_target_exposure_ppm,
        institution_rebalance_rate_ppm: state.institution_rebalance_rate_ppm,
        faction_budget_units: state.faction_budget_units,
        faction_strategic_target_ppm: state.faction_strategic_target_ppm,
        faction_strategic_pressure_bps: state.faction_strategic_pressure_bps,
        external_savings_rate_ppm: state.external_savings_rate_ppm,
        external_withdrawal_rate_ppm: state.external_withdrawal_rate_ppm,
        retail_activity_delta_ppm: open.retail_activity_delta_ppm,
        institution_activity_delta_ppm: open.institution_activity_delta_ppm,
        faction_activity_delta_ppm: open.faction_activity_delta_ppm,
        retail_participation_ppm: open.retail_participation_ppm,
        institution_participation_ppm: open.institution_participation_ppm,
        faction_participation_ppm: open.faction_participation_ppm,
        external_flow_pressure_bps: open.external_flow_pressure_bps,
        retail_flow_ppm: flow_metrics.retail_flow_ppm,
        institution_flow_ppm: flow_metrics.institution_flow_ppm,
        faction_flow_ppm: faction_flow_reconstructible.then_some(flow_metrics.faction_flow_ppm),
        flow_pressure_bps: faction_flow_reconstructible.then_some(flow_metrics.flow_pressure_bps),
        attention_ppm: open.attention_ppm,
        liquidity_stress_ppm: open.liquidity_stress_ppm,
        borrow_supply_hint_units: open.borrow_supply_hint_units,
        data_quality: open.data_quality.persisted_name().to_owned(),
        source_signals,
    })
}

fn build_signal_record(
    signal: &sxb_market::PublicMarketSignalV1,
) -> Result<MarketDatasetSignal, LiveFailure> {
    let effective_pressure_delta_bps = sxb_application::effective_pressure_delta_bps(
        signal.pressure_delta_bps,
        signal.source_weight_ppm,
    )
    .ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DATASET-SIGNAL", "effective pressure delta exceeds i64")
    })?;
    Ok(MarketDatasetSignal {
        kind: signal.kind.persisted_name().to_owned(),
        source_id: signal.source_id.clone(),
        source_hash: signal.source_hash.clone(),
        source_day: signal.source_day,
        market_id: signal.market_id.clone(),
        faction_id: signal.faction_id.clone(),
        related_commodity_id: signal.related_commodity_id.clone().unwrap_or_default(),
        attention_delta_ppm: signal.attention_delta_ppm,
        pressure_delta_bps: signal.pressure_delta_bps,
        confidence_ppm: signal.source_weight_ppm,
        source_weight_ppm: signal.source_weight_ppm,
        effective_pressure_delta_bps,
        expires_after_days: signal.expires_after_days,
    })
}

fn ensure_manifest(path: &Path, created_at: &str) -> Result<bool, LiveFailure> {
    if path.exists() {
        validate_manifest(path)?;
        return Ok(false);
    }
    let manifest = MarketDatasetManifest {
        schema_version: SCHEMA_VERSION,
        dataset: DATASET_ID,
        market_model_version: MARKET_WAVE_MODEL_VERSION,
        created_at: created_at.to_owned(),
        format: MANIFEST_FORMAT,
        records: MANIFEST_RECORDS,
    };
    let bytes = serde_json::to_vec(&manifest)
        .map_err(|error| LiveFailure::diagnostic("SXB-DATASET-SERIALIZE", error.to_string()))?;
    let created = write_new_atomic(path, &bytes)
        .map_err(|error| write_failure("write manifest", path, error))?;
    if !created {
        validate_manifest(path)?;
    }
    Ok(created)
}

fn ensure_archive_manifest(dataset_scope_root: &Path) -> Result<bool, LiveFailure> {
    let path = dataset_scope_root.join(ARCHIVE_MANIFEST_FILE);
    if path.exists() {
        validate_archive_manifest(&path)?;
        return Ok(false);
    }
    let dataset_scope_id = dataset_scope_root
        .file_name()
        .and_then(|value| value.to_str())
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| {
            LiveFailure::diagnostic(
                "SXB-DATASET-MANIFEST",
                "dataset scope root has no stable directory name",
            )
        })?
        .to_owned();
    let manifest = TrainingArchiveManifest {
        schema_version: SCHEMA_VERSION,
        format: ARCHIVE_FORMAT,
        dataset_scope_id,
    };
    let bytes = serde_json::to_vec(&manifest)
        .map_err(|error| LiveFailure::diagnostic("SXB-DATASET-SERIALIZE", error.to_string()))?;
    let created = write_new_atomic(&path, &bytes)
        .map_err(|error| write_failure("write archive manifest", &path, error))?;
    if !created {
        validate_archive_manifest(&path)?;
    }
    Ok(created)
}

fn validate_archive_manifest(path: &Path) -> Result<(), LiveFailure> {
    let bytes = fs::read(path).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DATASET-MANIFEST",
            format!("read archive manifest: {error}"),
        )
    })?;
    let value: Value = serde_json::from_slice(&bytes).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DATASET-MANIFEST",
            format!("parse archive manifest: {error}"),
        )
    })?;
    let object = value.as_object().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-DATASET-MANIFEST",
            "archive manifest is not a JSON object",
        )
    })?;
    if object.get("schemaVersion").and_then(Value::as_u64) != Some(u64::from(SCHEMA_VERSION))
        || object.get("format").and_then(Value::as_str) != Some(ARCHIVE_FORMAT)
        || object
            .get("datasetScopeId")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .is_none()
    {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-MANIFEST",
            "archive manifest fields do not match sector-bourse-training-archive-v1",
        ));
    }
    Ok(())
}

fn validate_manifest(path: &Path) -> Result<(), LiveFailure> {
    let bytes = fs::read(path).map_err(|error| {
        LiveFailure::diagnostic("SXB-DATASET-MANIFEST", format!("read manifest: {error}"))
    })?;
    let value: Value = serde_json::from_slice(&bytes).map_err(|error| {
        LiveFailure::diagnostic("SXB-DATASET-MANIFEST", format!("parse manifest: {error}"))
    })?;
    let object = value.as_object().ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DATASET-MANIFEST", "manifest is not a JSON object")
    })?;
    if object.get("schemaVersion").and_then(Value::as_u64) != Some(1)
        || object.get("dataset").and_then(Value::as_str) != Some(DATASET_ID)
        || object.get("marketModelVersion").and_then(Value::as_str)
            != Some(MARKET_WAVE_MODEL_VERSION)
        || object.get("createdAt").and_then(Value::as_str).is_none()
        || object.get("format").and_then(Value::as_str) != Some(MANIFEST_FORMAT)
        || object.get("records").and_then(Value::as_str) != Some(MANIFEST_RECORDS)
    {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-MANIFEST",
            "manifest fields do not match market-dataset-v1",
        ));
    }
    Ok(())
}

fn validate_existing_document(
    path: &Path,
    expected: &MarketDatasetDocument,
) -> Result<u64, LiveFailure> {
    let bytes = fs::read(path).map_err(|error| {
        LiveFailure::diagnostic("SXB-DATASET-READ", format!("read observation: {error}"))
    })?;
    let mut existing: Value = serde_json::from_slice(&bytes).map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-DATASET-CONFLICT",
            format!("parse observation: {error}"),
        )
    })?;
    let existing_object = existing.as_object_mut().ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DATASET-CONFLICT", "observation is not a JSON object")
    })?;
    if !matches!(existing_object.remove("recordedAt"), Some(Value::String(_))) {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-CONFLICT",
            "existing observation has no recordedAt",
        ));
    }
    let mut expected_value = serde_json::to_value(expected)
        .map_err(|error| LiveFailure::diagnostic("SXB-DATASET-SERIALIZE", error.to_string()))?;
    let expected_object = expected_value.as_object_mut().ok_or_else(|| {
        LiveFailure::diagnostic(
            "SXB-DATASET-SERIALIZE",
            "expected document is not an object",
        )
    })?;
    expected_object.remove("recordedAt");
    if existing != expected_value {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-CONFLICT",
            "existing observation differs from committed handle state",
        ));
    }
    u64::try_from(bytes.len()).map_err(|_| {
        LiveFailure::diagnostic("SXB-DATASET-OVERFLOW", "observation bytes exceed u64")
    })
}

fn write_new_atomic(path: &Path, bytes: &[u8]) -> io::Result<bool> {
    if path.exists() {
        return Ok(false);
    }
    let parent = path
        .parent()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "path has no parent"))?;
    fs::create_dir_all(parent)?;
    let id = NEXT_TEMP_ID.fetch_add(1, Ordering::Relaxed);
    let name = path
        .file_name()
        .and_then(|value| value.to_str())
        .unwrap_or("market-dataset");
    let temp = parent.join(format!(
        ".{name}.tmp-{}-{}-{id}",
        std::process::id(),
        now_unix_millis()
    ));
    let mut file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&temp)?;
    // 训练集是非权威遥测，不调用逐文件 fsync；完整写入后以同目录原子 rename 发布，读方只能
    // 看到完整旧文件、完整新文件或文件不存在。进程硬崩溃可能丢失最新未刷盘批次，但不会
    // 生成半截 JSON，也不会影响正式存档或后续安全重试。
    let write_result = file.write_all(bytes);
    drop(file);
    if let Err(error) = write_result {
        let _ = fs::remove_file(&temp);
        return Err(error);
    }
    match fs::rename(&temp, path) {
        Ok(()) => Ok(true),
        Err(error) => {
            let _ = fs::remove_file(&temp);
            if path.exists() {
                Ok(false)
            } else {
                Err(error)
            }
        }
    }
}

fn write_failure(action: &str, path: &Path, error: io::Error) -> LiveFailure {
    LiveFailure::diagnostic(
        "SXB-DATASET-WRITE",
        format!("{action} {}: {error}", path.display()),
    )
}

struct DatasetPaths<'a> {
    dataset_root: &'a Path,
    manifest_path: &'a Path,
    observation_path: &'a Path,
}

struct DatasetWriteSummary {
    outcome: &'static str,
    already_recorded: bool,
    record_count: usize,
    observation_bytes: u64,
    manifest_written: bool,
}

fn result(
    observation: &Observation,
    paths: &DatasetPaths<'_>,
    summary: DatasetWriteSummary,
) -> Result<RecordMarketDatasetResult, LiveFailure> {
    Ok(RecordMarketDatasetResult {
        schema_version: SCHEMA_VERSION,
        outcome: summary.outcome,
        already_recorded: summary.already_recorded,
        dataset_root: paths.dataset_root.to_string_lossy().into_owned(),
        manifest_path: paths.manifest_path.to_string_lossy().into_owned(),
        observation_path: paths.observation_path.to_string_lossy().into_owned(),
        generation_id: observation.generation.clone(),
        day_id: observation.day_id,
        tick: observation.tick,
        record_count: u64::try_from(summary.record_count).map_err(|_| {
            LiveFailure::diagnostic("SXB-DATASET-OVERFLOW", "record count exceeds u64")
        })?,
        observation_bytes: summary.observation_bytes,
        manifest_written: summary.manifest_written,
    })
}

fn now_unix_millis() -> u128 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis()
}

#[allow(clippy::arithmetic_side_effects)]
fn format_rfc3339_millis(unix_millis: u128) -> String {
    let seconds = (unix_millis / 1000) as i64;
    let millis = (unix_millis % 1000) as u32;
    let days = seconds.div_euclid(86_400);
    let day_seconds = seconds.rem_euclid(86_400);
    let (year, month, day) = civil_from_days(days);
    let hour = day_seconds / 3_600;
    let minute = (day_seconds % 3_600) / 60;
    let second = day_seconds % 60;
    if millis == 0 {
        format!("{year:04}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}Z")
    } else {
        format!("{year:04}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}.{millis:03}Z")
    }
}

#[allow(clippy::arithmetic_side_effects)]
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let day_of_era = z - era * 146_097;
    let year_of_era =
        (day_of_era - day_of_era / 1_460 + day_of_era / 36_524 - day_of_era / 146_096) / 365;
    let year = year_of_era + era * 400;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let month_prime = (5 * day_of_year + 2) / 153;
    let day = day_of_year - (153 * month_prime + 2) / 5 + 1;
    let month = if month_prime < 10 {
        month_prime + 3
    } else {
        month_prime - 9
    };
    (
        year + i64::from(month <= 2),
        u32::try_from(month).unwrap_or(1),
        u32::try_from(day).unwrap_or(1),
    )
}

// @sxb-wire-bindings-begin live_runtime_market_dataset.rs
#[path = "wire_generated/live_runtime_market_dataset.rs"]
mod _sxb_wire_generated_live_runtime_market_dataset;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_dataset::*;
// @sxb-wire-bindings-end live_runtime_market_dataset.rs

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeSet;
    use sxb_corporate::{
        CompanyAggregationKindV1, CompanyIdentityV1, CompanyLifecycleBlockerV1,
        CompanyLifecycleStateV1, CompanyMarketObservationV1, CompanyMarketOwnership,
        CompanyMarketVisibility, HistoryMaturity, InstrumentLifecycle, MarketExistence,
        ObservationQuality, OwnershipReview,
    };
    use sxb_market::{
        ConflictAdaptationStateV1, DataQuality, ParticipantFlowPolicyV1, ParticipantFlowStateV1,
        ParticipantMarketOpenInputV1, ParticipantOpenInput, ParticipantPublicSignalKindV1,
        PublicMarketSignalV1,
    };
    use sxb_types::{Quantity, RateBps, RatePpm};

    const CORE_FIELDS: [&str; 14] = [
        "cleanMarkRaw",
        "bidRaw",
        "askRaw",
        "spreadBps",
        "effectiveSpreadBps",
        "lotSizeUnits",
        "baseVolumeAtOpenUnits",
        "tickBudgetUnits",
        "dailyPlayerBudgetUnits",
        "dailyPlayerConsumedUnits",
        "permanentImpactBps",
        "inventoryPressureBps",
        "inventoryPressureCapBps",
        "previousCleanMarkRaw",
    ];
    const PARTICIPANT_NUMERIC_FIELDS: [&str; 25] = [
        "seed",
        "retailAttentionPpm",
        "retailSentimentPpm",
        "institutionValuationGapPpm",
        "institutionTargetExposurePpm",
        "institutionRebalanceRatePpm",
        "factionBudgetUnits",
        "factionStrategicTargetPpm",
        "factionStrategicPressureBps",
        "externalSavingsRatePpm",
        "externalWithdrawalRatePpm",
        "retailActivityDeltaPpm",
        "institutionActivityDeltaPpm",
        "factionActivityDeltaPpm",
        "retailParticipationPpm",
        "institutionParticipationPpm",
        "factionParticipationPpm",
        "externalFlowPressureBps",
        "retailFlowPpm",
        "institutionFlowPpm",
        "factionFlowPpm",
        "flowPressureBps",
        "attentionPpm",
        "liquidityStressPpm",
        "borrowSupplyHintUnits",
    ];
    const PARTICIPANT_FIELDS: [&str; 37] = [
        "contextHash",
        "openInputId",
        "seed",
        "instrumentSpecHash",
        "configHash",
        "previousDaySummaryHash",
        "participantStateHash",
        "participantPolicyVersion",
        "participantModelVersion",
        "flowStateHash",
        "flowPolicyHash",
        "retailAttentionPpm",
        "retailSentimentPpm",
        "institutionValuationGapPpm",
        "institutionTargetExposurePpm",
        "institutionRebalanceRatePpm",
        "factionBudgetUnits",
        "factionStrategicTargetPpm",
        "factionStrategicPressureBps",
        "externalSavingsRatePpm",
        "externalWithdrawalRatePpm",
        "retailActivityDeltaPpm",
        "institutionActivityDeltaPpm",
        "factionActivityDeltaPpm",
        "retailParticipationPpm",
        "institutionParticipationPpm",
        "factionParticipationPpm",
        "externalFlowPressureBps",
        "retailFlowPpm",
        "institutionFlowPpm",
        "factionFlowPpm",
        "flowPressureBps",
        "attentionPpm",
        "liquidityStressPpm",
        "borrowSupplyHintUnits",
        "dataQuality",
        "sourceSignals",
    ];
    const SIGNAL_FIELDS: [&str; 13] = [
        "kind",
        "sourceId",
        "sourceHash",
        "sourceDay",
        "marketId",
        "factionId",
        "relatedCommodityId",
        "attentionDeltaPpm",
        "pressureDeltaBps",
        "confidencePpm",
        "sourceWeightPpm",
        "effectivePressureDeltaBps",
        "expiresAfterDays",
    ];

    fn temp_root(label: &str) -> Result<PathBuf, Box<dyn std::error::Error>> {
        let root = std::env::temp_dir().join(format!(
            "sxb-market-dataset-{label}-{}-{}",
            std::process::id(),
            NEXT_TEMP_ID.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&root)?;
        Ok(root)
    }

    fn initialized_handle() -> Result<(u64, Observation), Box<dyn std::error::Error>> {
        let fixture: Value = serde_json::from_str(&super::super::initialize_test_fixture())?;
        let handle_id = fixture["handleId"]
            .as_u64()
            .ok_or("initialize fixture handleId is missing")?;
        let observation = super::super::run_handle(handle_id, |entry| entry.observation())
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        Ok((handle_id, observation))
    }

    fn dataset_capture_for_test(
        handle_id: u64,
        day_id: u64,
        tick: u64,
        sequence: u64,
    ) -> Result<DatasetWriteCapture, Box<dyn std::error::Error>> {
        super::super::run_handle(handle_id, |entry| {
            let mut observation = entry.observation()?;
            observation.day_id = day_id;
            observation.tick = tick;
            observation.sequence = sequence;
            Ok(DatasetWriteCapture {
                observation,
                market: entry.committed.market.clone(),
                company_day: entry.committed.company_day.clone(),
            })
        })
        .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic).into())
    }

    fn internal_request(root: &Path, observation: &Observation) -> RecordMarketDatasetRequest {
        RecordMarketDatasetRequest {
            schema_version: SCHEMA_VERSION,
            common_root: root.to_string_lossy().into_owned(),
            expected_generation: observation.generation.clone(),
            expected_sequence: observation.sequence,
            expected_day_id: observation.day_id,
            expected_tick: observation.tick,
            developer_mode: true,
            dataset_action: ACTION_ENQUEUE.to_owned(),
        }
    }

    fn wire_request(
        root: &Path,
        observation: &Observation,
    ) -> sxb_protocol::generated::sxb::protocol::SxbOp158RecordMarketDatasetRequestV1T {
        let mut request =
            sxb_protocol::generated::sxb::protocol::SxbOp158RecordMarketDatasetRequestV1T::default(
            );
        request.schema_version = SCHEMA_VERSION;
        request.common_root = Some(root.to_string_lossy().into_owned());
        request.expected_generation = Some(observation.generation.clone());
        request.expected_sequence = observation.sequence;
        request.expected_day_id = observation.day_id;
        request.expected_tick = observation.tick;
        request.developer_mode = true;
        request.dataset_action = Some(ACTION_ENQUEUE.to_owned());
        request
    }

    fn participant_fixture() -> Result<ParticipantMarketContextV1, Box<dyn std::error::Error>> {
        participant_fixture_with_faction_activity(3_000)
    }

    fn participant_fixture_with_faction_activity(
        faction_activity_delta_ppm: i64,
    ) -> Result<ParticipantMarketContextV1, Box<dyn std::error::Error>> {
        let policy_source = sxb_application::default_participant_flow_policy()
            .map_err(|error| error.diagnostic_code().to_owned())?;
        let mut policy = ParticipantFlowPolicyV1 {
            schema_version: policy_source.schema_version,
            canonical_encoding_version: policy_source.canonical_encoding_version,
            participant_policy_version: u64::try_from(policy_source.participant_policy_version)?,
            model_version: policy_source.model_version,
            retail_sentiment_weight_ppm: policy_source.retail_sentiment_weight_ppm,
            institution_rebalance_weight_ppm: policy_source.institution_rebalance_weight_ppm,
            faction_activation_weight_ppm: policy_source.faction_activation_weight_ppm,
            retail_pressure_weight_bps: policy_source.retail_pressure_weight_bps,
            institution_pressure_weight_bps: policy_source.institution_pressure_weight_bps,
            faction_pressure_weight_bps: policy_source.faction_pressure_weight_bps,
            pressure_cap_bps: policy_source.pressure_cap_bps,
            base_liquidity_stress_ppm: policy_source.base_liquidity_stress_ppm,
            retail_stress_weight_ppm: policy_source.retail_stress_weight_ppm,
            institution_stress_weight_ppm: policy_source.institution_stress_weight_ppm,
            faction_stress_weight_ppm: policy_source.faction_stress_weight_ppm,
            stress_cap_ppm: policy_source.stress_cap_ppm,
            institution_rebalance_rate_cap_ppm: policy_source.institution_rebalance_rate_cap_ppm,
            faction_budget_cap_units: policy_source.faction_budget_cap_units,
            external_flow_influence_ppm: policy_source.external_flow_influence_ppm,
            policy_hash: String::new(),
        };
        policy.policy_hash = policy.recompute_hash()?.to_owned();
        let mut state = ParticipantFlowStateV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:aaa".to_owned(),
            day_id: 7,
            state_version: 1,
            participant_model_version: policy.model_version.clone(),
            source_generation: "0000000001".to_owned(),
            retail_attention_ppm: 100_000,
            retail_sentiment_ppm: 20_000,
            institution_valuation_gap_ppm: -10_000,
            institution_target_exposure_ppm: 510_000,
            institution_rebalance_rate_ppm: 300_000,
            faction_budget_units: 1_000,
            faction_strategic_target_ppm: 520_000,
            faction_strategic_pressure_bps: 1_000,
            external_savings_rate_ppm: 0,
            external_withdrawal_rate_ppm: 0,
            last_policy_hash: policy.policy_hash.clone(),
            state_hash: String::new(),
        };
        state.state_hash = state.recompute_hash()?.to_owned();
        let open = ParticipantOpenInput::new(
            1,
            "participant.open.0001".to_owned(),
            "equity:aaa".to_owned(),
            "a".repeat(64),
            7,
            "0000000001".to_owned(),
            42,
            "b".repeat(64),
            policy.participant_policy_version,
            1,
            state.state_hash.clone(),
            None,
            "c".repeat(64),
            1,
            RatePpm::from_ppm(1_000)?,
            RatePpm::from_ppm(2_000)?,
            RatePpm::from_ppm(faction_activity_delta_ppm)?,
            RatePpm::from_unit_interval(100_000)?,
            RatePpm::from_unit_interval(200_000)?,
            RatePpm::from_unit_interval(300_000)?,
            RateBps::from_minor_units(5_000)?,
            RatePpm::from_unit_interval(400_000)?,
            RatePpm::from_unit_interval(100_000)?,
            Quantity::from_units(500)?,
            DataQuality::Valid,
        )?;
        let open_snapshot = ParticipantMarketOpenInputV1::from_current(&open)?;
        let conflict = ConflictAdaptationStateV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:aaa".to_owned(),
            day_id: 7,
            state_version: 1,
            policy_hash: policy.policy_hash.clone(),
            war_intensity_ppm: 0,
            expected_war_risk_bps: 0,
            war_adaptation_ppm: 0,
            war_fatigue_ppm: 0,
            material_damage_surprise_bps: 0,
            applied_damage_source_hashes: Vec::new(),
            state_hash: String::new(),
        };
        let signal = PublicMarketSignalV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            kind: ParticipantPublicSignalKindV1::CommodityDeficit,
            source_id: "signal-a".to_owned(),
            source_day: 7,
            market_id: "market-a".to_owned(),
            faction_id: "faction-a".to_owned(),
            related_commodity_id: Some("fuel".to_owned()),
            attention_delta_ppm: 10_000,
            pressure_delta_bps: -5,
            faction_activation_ppm: 100_000,
            liquidity_reduction_ppm: 20_000,
            source_weight_ppm: 500_000,
            capacity_loss_ppm: None,
            output_loss_ppm: None,
            route_disruption_ppm: None,
            market_access_loss_ppm: None,
            expected_damage_bps: None,
            war_intensity_ppm: None,
            expires_after_days: 2,
            source_hash: String::new(),
        };
        Ok(ParticipantMarketContextV1::from_parts(
            open_snapshot,
            state,
            policy,
            conflict,
            vec![signal],
        )?)
    }

    #[test]
    fn typed_enqueue_defers_disk_until_flush_and_replays_existing(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        discard_pending_dataset_writes(handle_id);
        let root = temp_root("deferred")?;
        let mut request = wire_request(&root, &observation);
        let first = super::invoke_op_158_live(handle_id, &request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.detail))?;
        assert_eq!(
            first.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::PROJECTED
        );
        let sxb_protocol::OperationResultHighT::SxbOp158RecordMarketDatasetResultV1(result) =
            first.high_result
        else {
            return Err("unexpected ABI158 result variant".into());
        };
        assert_eq!(result.outcome.as_deref(), Some(STATUS_QUEUED));
        assert!(!result.already_recorded);
        assert!(!result.manifest_written);
        assert_eq!(result.record_count, 2);
        // 日推进阶段只入内存队列，连数据集目录都不能出现。
        assert_eq!(pending_dataset_write_count(handle_id), 1);
        assert!(!dataset_root(&root).exists());

        let duplicate = super::invoke_op_158_live(handle_id, &request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.detail))?;
        assert_eq!(
            duplicate.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::PROJECTED
        );
        assert_eq!(pending_dataset_write_count(handle_id), 1);

        request.dataset_action = Some(ACTION_FLUSH.to_owned());
        let flushed = super::invoke_op_158_live(handle_id, &request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.detail))?;
        assert_eq!(
            flushed.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::PROJECTED
        );
        let sxb_protocol::OperationResultHighT::SxbOp158RecordMarketDatasetResultV1(flushed_result) =
            flushed.high_result
        else {
            return Err("unexpected ABI158 flush result variant".into());
        };
        assert_eq!(flushed_result.outcome.as_deref(), Some(STATUS_FLUSHED));
        assert!(!flushed_result.already_recorded);
        assert!(flushed_result.manifest_written);
        assert_eq!(flushed_result.record_count, 2);
        assert!(flushed_result.observation_bytes > 0);
        assert_eq!(pending_dataset_write_count(handle_id), 0);
        let observation_path = PathBuf::from(
            flushed_result
                .observation_path
                .as_deref()
                .ok_or("observationPath is missing")?,
        );
        let observation_name = observation_path
            .file_name()
            .and_then(|value| value.to_str())
            .ok_or("observation file name is missing")?;
        assert!(
            observation_name.starts_with(&format!(
                "observations-{}-{}-{}-",
                observation.generation, observation.day_id, observation.tick
            )),
            "observation file must be content addressed: {observation_name}"
        );
        assert!(observation_path
            .parent()
            .and_then(Path::parent)
            .is_some_and(|scope_root| scope_root.join(ARCHIVE_MANIFEST_FILE).is_file()));
        let manifest_path = PathBuf::from(
            flushed_result
                .manifest_path
                .as_deref()
                .ok_or("manifestPath is missing")?,
        );
        let document: Value = serde_json::from_slice(&fs::read(&observation_path)?)?;
        assert_eq!(document["schemaVersion"], 1);
        assert_eq!(document["dataset"], DATASET_ID);
        assert_eq!(document["marketModelVersion"], MARKET_WAVE_MODEL_VERSION);
        assert!(document["recordedAt"].as_str().is_some());
        assert_eq!(document["generationId"], observation.generation.as_str());
        assert_eq!(document["dayId"], observation.day_id);
        assert_eq!(document["tick"], observation.tick);
        let records = document["records"]
            .as_array()
            .ok_or("records are missing")?;
        assert_eq!(records.len(), 2);
        for record in records {
            assert!(record.get("participant").is_none());
            for field in CORE_FIELDS {
                assert!(record.get(field).is_some(), "missing record field {field}");
            }
            assert_eq!(record["previousCleanMarkRaw"], i64::MIN);
            assert!(record["recentCleanMarks"].is_array());
            assert!(record["instrumentStatus"].is_string());
            assert!(record["availability"].is_string());
        }
        let manifest: Value = serde_json::from_slice(&fs::read(&manifest_path)?)?;
        assert_eq!(manifest["schemaVersion"], 1);
        assert_eq!(manifest["dataset"], DATASET_ID);
        assert_eq!(manifest["marketModelVersion"], MARKET_WAVE_MODEL_VERSION);
        assert_eq!(manifest["format"], MANIFEST_FORMAT);
        assert_eq!(manifest["records"], MANIFEST_RECORDS);
        let first_bytes = fs::read(&observation_path)?;

        let empty = super::invoke_op_158_live(handle_id, &request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.detail))?;
        let sxb_protocol::OperationResultHighT::SxbOp158RecordMarketDatasetResultV1(empty_result) =
            empty.high_result
        else {
            return Err("unexpected ABI158 empty flush result variant".into());
        };
        assert_eq!(empty_result.outcome.as_deref(), Some(STATUS_EMPTY));
        assert_eq!(empty_result.record_count, 0);
        assert!(!empty_result.manifest_written);

        request.dataset_action = Some(ACTION_ENQUEUE.to_owned());
        let _ = super::invoke_op_158_live(handle_id, &request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.detail))?;
        request.dataset_action = Some(ACTION_FLUSH.to_owned());
        let replayed = super::invoke_op_158_live(handle_id, &request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.detail))?;
        let sxb_protocol::OperationResultHighT::SxbOp158RecordMarketDatasetResultV1(
            replayed_result,
        ) = replayed.high_result
        else {
            return Err("unexpected ABI158 replay flush result variant".into());
        };
        assert_eq!(replayed_result.outcome.as_deref(), Some(STATUS_FLUSHED));
        assert!(replayed_result.already_recorded);
        assert!(!replayed_result.manifest_written);
        assert_eq!(first_bytes, fs::read(&observation_path)?);
        discard_pending_dataset_writes(handle_id);
        let _ = fs::remove_dir_all(root);
        Ok(())
    }

    #[test]
    fn document_fingerprint_ignores_recorded_at_but_detects_content_changes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let first = serde_json::json!({
            "schemaVersion": 1,
            "dataset": DATASET_ID,
            "recordedAt": "2026-01-01T00:00:00.000Z",
            "generationId": "0000000001",
            "dayId": 7,
            "tick": 0,
            "records": [{"instrumentId": "equity:a", "cleanMarkRaw": 100}]
        });
        let same_content = serde_json::json!({
            "schemaVersion": 1,
            "dataset": DATASET_ID,
            "recordedAt": "2026-01-02T00:00:00.000Z",
            "generationId": "0000000001",
            "dayId": 7,
            "tick": 0,
            "records": [{"instrumentId": "equity:a", "cleanMarkRaw": 100}]
        });
        let replay_branch = serde_json::json!({
            "schemaVersion": 1,
            "dataset": DATASET_ID,
            "recordedAt": "2026-01-02T00:00:00.000Z",
            "generationId": "0000000001",
            "dayId": 7,
            "tick": 0,
            "records": [{"instrumentId": "equity:a", "cleanMarkRaw": 101}]
        });
        let first_fingerprint = document_fingerprint(&first, "SXB-DATASET-SERIALIZE")
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        let same_fingerprint = document_fingerprint(&same_content, "SXB-DATASET-SERIALIZE")
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        let branch_fingerprint = document_fingerprint(&replay_branch, "SXB-DATASET-SERIALIZE")
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(first_fingerprint, same_fingerprint);
        assert_ne!(first_fingerprint, branch_fingerprint);
        assert_eq!(32, first_fingerprint.len());
        assert_eq!("5362dd9f077b18ea7ea0d6e36467288e", first_fingerprint);
        Ok(())
    }

    #[test]
    fn company_disruption_record_exposes_market_branch_link_fields(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let record = CompanyDisruptionDatasetRecord {
            company_id: "company-a".to_owned(),
            instrument_id: "equity:company-a".to_owned(),
            generation_id: "0000000001".to_owned(),
            day_id: 7,
            tick: 0,
            monthly_operating_income_raw: 100,
            remaining_disruption_days: None,
            remaining_disruption_days_milli: None,
            elapsed_observation_days: None,
            permanent_damage_cost_raw: None,
            restart_cost_raw: None,
            clean_mark_raw: Some(1000),
            company_state_hash: "a".repeat(64),
            shutdown_baseline_state_hash: None,
            last_valid_observation_day: Some(7),
            market_snapshot_hash: Some("b".repeat(64)),
            market_previous_day_summary_hash: Some("c".repeat(64)),
        };
        let value = serde_json::to_value(record)?;
        let snapshot = "b".repeat(64);
        let previous = "c".repeat(64);
        assert_eq!(
            value["marketSnapshotHash"].as_str(),
            Some(snapshot.as_str())
        );
        assert_eq!(
            value["marketPreviousDaySummaryHash"].as_str(),
            Some(previous.as_str())
        );
        Ok(())
    }

    #[test]
    fn pending_training_window_retains_only_most_recent_observations(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, _) = initialized_handle()?;
        discard_pending_dataset_writes(handle_id);
        for (day, sequence) in [(10, 1), (11, 2), (12, 3)] {
            let capture = dataset_capture_for_test(handle_id, day, 0, sequence)?;
            let outcome = enqueue_pending_dataset_write_with_limit(handle_id, capture, 2)
                .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
            assert_eq!(
                outcome,
                if day == 12 {
                    STATUS_QUEUED_TRIMMED
                } else {
                    STATUS_QUEUED
                }
            );
        }
        let state = lock_pending_dataset_writes();
        let days: Vec<u64> = state
            .pending
            .iter()
            .filter(|entry| entry.handle_id == handle_id)
            .map(|entry| entry.capture.observation.day_id)
            .collect();
        assert_eq!(days, vec![11, 12]);
        drop(state);
        discard_pending_dataset_writes(handle_id);
        Ok(())
    }

    #[test]
    fn participant_and_source_signal_serialize_closed_legacy_camel_case_fields(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let context = participant_fixture()?;
        let participant = build_participant_record(&context, 1_000_000)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        let value = serde_json::to_value(&participant)?;
        let object = value
            .as_object()
            .ok_or("participant serialization is not an object")?;
        let keys = object.keys().map(String::as_str).collect::<BTreeSet<_>>();
        let expected = PARTICIPANT_FIELDS.into_iter().collect::<BTreeSet<_>>();
        assert_eq!(keys, expected);
        let numeric_keys = PARTICIPANT_NUMERIC_FIELDS
            .iter()
            .filter(|field| object.get(**field).and_then(Value::as_i64).is_some())
            .count();
        assert_eq!(numeric_keys, 23);
        assert!(value["factionFlowPpm"].is_null());
        assert!(value["flowPressureBps"].is_null());
        assert_eq!(
            value["participantPolicyVersion"],
            context.flow_policy().participant_policy_version
        );
        assert_eq!(value["dataQuality"], "VALID");
        assert_eq!(value["retailAttentionPpm"], 100_000);
        assert_eq!(value["borrowSupplyHintUnits"], 500);
        let signals = value["sourceSignals"]
            .as_array()
            .ok_or("sourceSignals is not an array")?;
        assert_eq!(signals.len(), 1);
        let signal = signals[0]
            .as_object()
            .ok_or("signal serialization is not an object")?;
        let signal_keys = signal.keys().map(String::as_str).collect::<BTreeSet<_>>();
        let expected_signal = SIGNAL_FIELDS.into_iter().collect::<BTreeSet<_>>();
        assert_eq!(signal_keys, expected_signal);
        assert_eq!(signal["kind"], "COMMODITY_DEFICIT");
        assert_eq!(signal["relatedCommodityId"], "fuel");
        assert_eq!(signal["confidencePpm"], 500_000);
        assert_eq!(signal["sourceWeightPpm"], 500_000);
        assert_eq!(signal["effectivePressureDeltaBps"], -3);
        assert!(!signal.contains_key("liquidityReductionPpm"));
        let liquidity_reduction_ppm = signal
            .get("liquidityReductionPpm")
            .and_then(Value::as_i64)
            .unwrap_or(0);
        assert_eq!(liquidity_reduction_ppm, 0);
        Ok(())
    }

    #[test]
    fn participant_flow_fields_remain_numeric_without_faction_activation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let context = participant_fixture_with_faction_activity(0)?;
        let participant = build_participant_record(&context, 1_000_000)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        let value = serde_json::to_value(&participant)?;
        let numeric_keys = PARTICIPANT_NUMERIC_FIELDS
            .iter()
            .filter(|field| value.get(**field).and_then(Value::as_i64).is_some())
            .count();
        assert_eq!(numeric_keys, 25);
        assert_eq!(value["factionFlowPpm"], 0);
        assert!(value["flowPressureBps"].is_i64());
        Ok(())
    }

    #[test]
    fn flush_uses_save_time_scope_root_for_previously_queued_observations(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        discard_pending_dataset_writes(handle_id);
        let enqueue_root = temp_root("enqueue-save")?;
        let flush_root = temp_root("flush-save")?;
        let mut enqueue = internal_request(&enqueue_root, &observation);
        let queued = op_158_record_market_dataset_live_typed(handle_id, enqueue.clone())
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(queued.2.outcome, STATUS_QUEUED);

        // 自动保存或“另存为”在真正保存时才确定目标存档目录；排队时看到的旧目录不能复用。
        enqueue.common_root = flush_root.to_string_lossy().into_owned();
        enqueue.dataset_action = ACTION_FLUSH.to_owned();
        let flushed = op_158_record_market_dataset_live_typed(handle_id, enqueue)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(flushed.2.outcome, STATUS_FLUSHED);
        let observation_path = PathBuf::from(flushed.2.observation_path);
        assert!(observation_path.starts_with(dataset_root(&flush_root)));
        assert!(!dataset_root(&enqueue_root).exists());
        assert!(observation_path.is_file());

        discard_pending_dataset_writes(handle_id);
        let _ = fs::remove_dir_all(enqueue_root);
        let _ = fs::remove_dir_all(flush_root);
        Ok(())
    }

    #[test]
    fn modified_existing_observation_returns_conflict_without_overwrite(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        discard_pending_dataset_writes(handle_id);
        let root = temp_root("conflict")?;
        let mut request = internal_request(&root, &observation);
        let _ = op_158_record_market_dataset_live_typed(handle_id, request.clone())
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        request.dataset_action = ACTION_FLUSH.to_owned();
        let first = op_158_record_market_dataset_live_typed(handle_id, request.clone())
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        let observation_path = PathBuf::from(first.2.observation_path);
        let mut document: Value = serde_json::from_slice(&fs::read(&observation_path)?)?;
        let record = document["records"]
            .as_array_mut()
            .and_then(|records| records.first_mut())
            .ok_or("observation record is missing")?;
        record["cleanMarkRaw"] = serde_json::json!(1);
        let modified = serde_json::to_vec_pretty(&document)?;
        fs::write(&observation_path, &modified)?;

        request.dataset_action = ACTION_ENQUEUE.to_owned();
        let _ = op_158_record_market_dataset_live_typed(handle_id, request.clone())
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        request.dataset_action = ACTION_FLUSH.to_owned();
        let failure = op_158_record_market_dataset_live_typed(handle_id, request)
            .expect_err("modified observation must conflict");
        assert_eq!(failure.code, "SXB-DATASET-CONFLICT");
        assert_eq!(fs::read(&observation_path)?, modified);
        // 同一内容指纹文件被改坏会清空本会话待写队列并封锁后续入队，避免永久卡在每次保存。
        assert_eq!(pending_dataset_write_count(handle_id), 0);
        let skipped = op_158_record_market_dataset_live_typed(
            handle_id,
            internal_request(&root, &observation),
        )
        .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(skipped.2.outcome, STATUS_SKIPPED);
        assert_eq!(pending_dataset_write_count(handle_id), 0);
        discard_pending_dataset_writes(handle_id);
        let recovered = op_158_record_market_dataset_live_typed(
            handle_id,
            internal_request(&root, &observation),
        )
        .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(recovered.2.outcome, STATUS_QUEUED);
        discard_pending_dataset_writes(handle_id);
        let _ = fs::remove_dir_all(root);
        Ok(())
    }

    #[test]
    fn rejects_disabled_relative_root_and_stale_fence_without_writing(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        discard_pending_dataset_writes(handle_id);
        let root = temp_root("reject")?;
        let dataset_root = super::dataset_root(&root);
        let mut disabled = internal_request(&root, &observation);
        disabled.developer_mode = false;
        let failure = op_158_record_market_dataset_live_typed(handle_id, disabled)
            .expect_err("disabled recording must fail");
        assert_eq!(failure.code, "SXB-DATASET-DISABLED");
        assert!(!dataset_root.exists());
        let mut relative = internal_request(&root, &observation);
        relative.common_root = "relative/common".to_owned();
        let failure = op_158_record_market_dataset_live_typed(handle_id, relative)
            .expect_err("relative root must fail");
        assert_eq!(failure.code, "SXB-DATASET-ROOT");
        let mut stale = internal_request(&root, &observation);
        stale.expected_tick = observation.tick + 1;
        let failure = op_158_record_market_dataset_live_typed(handle_id, stale)
            .expect_err("stale fence must fail");
        assert_eq!(failure.code, "SXB-DATASET-FENCE");
        let mut invalid_action = internal_request(&root, &observation);
        invalid_action.dataset_action = "UNKNOWN".to_owned();
        let failure = op_158_record_market_dataset_live_typed(handle_id, invalid_action)
            .expect_err("unknown action must fail");
        assert_eq!(failure.code, "SXB-DATASET-ACTION");
        assert_eq!(pending_dataset_write_count(handle_id), 0);
        let _ = op_158_record_market_dataset_live_typed(
            handle_id,
            internal_request(&root, &observation),
        )
        .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(pending_dataset_write_count(handle_id), 1);
        let mut discard = internal_request(&root, &observation);
        discard.developer_mode = false;
        discard.common_root = "relative/common".to_owned();
        discard.dataset_action = ACTION_DISCARD.to_owned();
        let discarded = op_158_record_market_dataset_live_typed(handle_id, discard)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(discarded.2.outcome, STATUS_DISCARDED);
        assert_eq!(pending_dataset_write_count(handle_id), 0);
        assert!(!dataset_root.exists());
        let _ = fs::remove_dir_all(root);
        Ok(())
    }

    #[test]
    fn failed_write_returns_stable_error_without_observation_file(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        discard_pending_dataset_writes(handle_id);
        let root = temp_root("blocked")?;
        let blocked = root.join("not-a-directory");
        fs::write(&blocked, b"blocked")?;
        let mut request = internal_request(&blocked, &observation);
        // 入队阶段不检查或创建目录，因此阻塞路径错误只能在实际保存 flush 时暴露。
        let _ = op_158_record_market_dataset_live_typed(handle_id, request.clone())
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        request.dataset_action = ACTION_FLUSH.to_owned();
        let failure = op_158_record_market_dataset_live_typed(handle_id, request.clone())
            .expect_err("blocked root must fail on flush");
        assert_eq!(failure.code, "SXB-DATASET-WRITE");
        assert!(fs::metadata(&blocked)?.is_file());
        assert_eq!(pending_dataset_write_count(handle_id), 1);
        fs::remove_file(&blocked)?;
        fs::create_dir_all(&blocked)?;
        let retried = op_158_record_market_dataset_live_typed(handle_id, request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(retried.2.outcome, STATUS_FLUSHED);
        assert_eq!(pending_dataset_write_count(handle_id), 0);
        discard_pending_dataset_writes(handle_id);
        let _ = fs::remove_dir_all(root);
        Ok(())
    }

    #[test]
    fn closing_handle_discards_unsaved_training_observations_without_writing(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        discard_pending_dataset_writes(handle_id);
        let root = temp_root("close-discard")?;
        let request = internal_request(&root, &observation);
        let _ = op_158_record_market_dataset_live_typed(handle_id, request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(pending_dataset_write_count(handle_id), 1);
        assert!(!dataset_root(&root).exists());

        let closed =
            super::super::op_008_close_live_typed(handle_id, super::super::EmptyTypedRequest {})
                .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(closed.1, "CLOSED");
        assert_eq!(pending_dataset_write_count(handle_id), 0);
        assert!(!dataset_root(&root).exists());
        let _ = fs::remove_dir_all(root);
        Ok(())
    }

    #[test]
    fn legacy_timestamp_and_safe_token_shapes_are_stable() {
        assert_eq!(
            format_rfc3339_millis(1_700_000_000_123),
            "2023-11-14T22:13:20.123Z"
        );
        assert_eq!(safe_token("gen/a-b_1.json"), "gen_a-b_1_json");
    }

    #[test]
    fn company_fundamentals_aggregate_generic_faction_and_sector_strength(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let state_a = lifecycle_state(
            "company-a",
            "faction-a",
            "industry",
            "market-a",
            1_000,
            10_000,
        )?;
        let state_b = lifecycle_state(
            "company-b",
            "faction-a",
            "industry",
            "market-b",
            2_000,
            20_000,
        )?;
        let state_c = lifecycle_state("company-c", "faction-b", "energy", "market-c", 500, 5_000)?;
        let fundamentals =
            build_company_fundamentals([&state_a, &state_b, &state_c].into_iter())
                .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        let a = fundamentals
            .values()
            .find(|value| {
                value
                    .market_exposures
                    .iter()
                    .any(|exposure| exposure.market_id == "market-a")
            })
            .ok_or_else(|| {
                format!(
                    "company-a fundamentals are missing; values={:?}",
                    fundamentals
                        .values()
                        .map(|value| value
                            .market_exposures
                            .iter()
                            .map(|exposure| exposure.market_id.as_str())
                            .collect::<Vec<_>>())
                        .collect::<Vec<_>>()
                )
            })?;
        let c = fundamentals
            .values()
            .find(|value| {
                value
                    .market_exposures
                    .iter()
                    .any(|exposure| exposure.market_id == "market-c")
            })
            .ok_or("company-c fundamentals are missing")?;
        assert_eq!(a.faction_company_count, 2);
        assert_eq!(a.faction_market_count, 2);
        assert_eq!(a.faction_economic_flow_proxy, 3_000);
        assert_eq!(a.faction_asset_proxy, 30_000);
        assert_eq!(a.sector_company_count, 2);
        assert_eq!(a.sector_economic_flow_proxy, 3_000);
        assert_eq!(a.sector_asset_proxy, 30_000);
        assert_eq!(a.market_exposures.len(), 1);
        assert_eq!(a.market_exposures[0].market_id, "market-a");
        assert_eq!(c.faction_company_count, 1);
        assert_eq!(c.faction_market_count, 1);
        assert_eq!(c.faction_economic_flow_proxy, 500);
        Ok(())
    }

    fn lifecycle_state(
        company_id: &str,
        faction_id: &str,
        sector: &str,
        market_id: &str,
        flow: u64,
        assets: u64,
    ) -> Result<CompanyLifecycleStateV1, Box<dyn std::error::Error>> {
        let (aggregation_kind, independent_market_id) = if company_id == "company-b" {
            (
                CompanyAggregationKindV1::IndependentMarketCompany,
                Some(market_id.to_owned()),
            )
        } else {
            (CompanyAggregationKindV1::FactionSectorConsortium, None)
        };
        let identity = CompanyIdentityV1::new(
            aggregation_kind,
            faction_id.to_owned(),
            sector.to_owned(),
            independent_market_id,
            1,
            format!("company.test.{company_id}"),
        )?;
        let coverage = RatePpm::from_ppm(1_000_000)?;
        let observation = CompanyMarketObservationV1::new(
            market_id.to_owned(),
            format!("{market_id}-instance"),
            "a".repeat(64),
            Some(faction_id.to_owned()),
            CompanyMarketOwnership::Npc,
            CompanyMarketVisibility::Visible,
            sector.to_owned(),
            true,
            coverage,
            flow,
            assets,
            true,
            true,
            1,
            false,
        )?;
        Ok(CompanyLifecycleStateV1::new(
            identity,
            MarketExistence::Present,
            ObservationQuality::Valid,
            HistoryMaturity::Mature,
            OwnershipReview::None,
            InstrumentLifecycle::Active,
            true,
            1,
            10,
            1,
            0,
            0,
            1,
            0,
            10,
            None,
            "b".repeat(64),
            "c".repeat(64),
            coverage,
            flow,
            assets,
            vec![market_id.to_owned()],
            vec![observation],
            Vec::new(),
            Vec::<CompanyLifecycleBlockerV1>::new(),
            "d".repeat(64),
        )?)
    }

    #[test]
    fn company_disruption_aggregation_preserves_missing_evidence_and_sums_complete_metrics(
    ) -> Result<(), Box<dyn std::error::Error>> {
        use sxb_corporate::IndustryDisruptionFacilityEvidenceV1;

        let baseline = IndustryDisruptionLedgerSnapshotV1::new(
            10,
            vec![
                IndustryDisruptionFacilityEvidenceV1::new(
                    "market-a:industry-a".to_owned(),
                    Some(100),
                    Some(1_500),
                    Some(200),
                    Some(300),
                    false,
                    true,
                )?,
                IndustryDisruptionFacilityEvidenceV1::new(
                    "market-a:industry-b".to_owned(),
                    Some(100),
                    Some(2_500),
                    None,
                    Some(400),
                    false,
                    true,
                )?,
                IndustryDisruptionFacilityEvidenceV1::new(
                    "market-b:industry-a".to_owned(),
                    Some(100),
                    Some(5_000),
                    Some(1),
                    Some(2),
                    false,
                    true,
                )?,
            ],
        )?;
        let covered = ["market-a".to_owned()];
        let metrics =
            aggregate_facility_metrics(&baseline, &covered).map_err(|failure| failure.code)?;
        assert_eq!(metrics.remaining_disruption_days_milli, Some(4_000));
        assert_eq!(metrics.permanent_damage_cost_raw, None);
        assert_eq!(metrics.restart_cost_raw, Some(700));
        let missing = aggregate_facility_metrics(&baseline, &["market-c".to_owned()])
            .map_err(|failure| failure.code)?;
        assert_eq!(missing.remaining_disruption_days_milli, None);
        assert_eq!(missing.permanent_damage_cost_raw, None);
        assert_eq!(missing.restart_cost_raw, None);
        Ok(())
    }
}
