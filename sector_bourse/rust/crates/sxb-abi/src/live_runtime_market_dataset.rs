//! 开发者模式市场数据集录制的 ABI158 handle 投影。
//!
//! 职责：从当前 committed market handle 生成 `market-dataset-v1` JSON、维护 manifest、
//! 校验同 generation/day/tick 的幂等文件，并原子写入 Java 提供的 common 根目录下的固定数据集路径。
//! 边界：不修改 handle、账户、订单、账本或存档状态；不读取游戏 API；所有 JSON 字段映射与写入
//! 规则都在 Rust 单源完成。

use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, VecDeque};
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};
use sxb_application::LiveMarketStateV1;
use sxb_corporate::{CompanyDaySnapshotV1, IndustryDisruptionLedgerSnapshotV1};
use sxb_market::FillStagedCommitMarketStateV1;
use sxb_market::ParticipantMarketContextV1;

use super::{run_handle, LiveFailure, Observation};

const SCHEMA_VERSION: u32 = 1;
const DATASET_ID: &str = "market-dataset-v1";
const DATASET_RELATIVE_ROOT: &str = "sector_bourse/datasets/market-dataset-v1";
const COMPANY_DISRUPTION_DATASET_ID: &str = "company-disruption-observation-v1";
const COMPANY_DISRUPTION_DATASET_RELATIVE_ROOT: &str =
    "sector_bourse/datasets/company-disruption-observation-v1";
const MANIFEST_FILE: &str = "dataset.json";
const MANIFEST_FORMAT: &str = "one JSON document per committed generation/day/tick";
const MANIFEST_RECORDS: &str = "one market observation per instrument";
const COMPANY_MANIFEST_RECORDS: &str = "one disruption observation per company";
const STATUS_RECORDED: &str = "RECORDED";
const STATUS_ALREADY_RECORDED: &str = "ALREADY_RECORDED";
const STATUS_PROJECTED: &str = "PROJECTED";
const STATUS_QUEUED: &str = "QUEUED";
const STATUS_REPLAYED: &str = "REPLAYED";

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
    participant: Option<MarketDatasetParticipant>,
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
    created_at: String,
    format: &'static str,
    records: &'static str,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyDisruptionDatasetDocument {
    schema_version: u32,
    dataset: &'static str,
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
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyDisruptionDatasetManifest {
    schema_version: u32,
    dataset: &'static str,
    created_at: String,
    format: &'static str,
    records: &'static str,
}

struct AggregatedFacilityMetrics {
    remaining_disruption_days_milli: Option<i64>,
    permanent_damage_cost_raw: Option<i64>,
    restart_cost_raw: Option<i64>,
}

pub(crate) fn op_158_record_market_dataset_live_typed(
    handle_id: u64,
    request: RecordMarketDatasetRequest,
) -> Result<(Observation, &'static str, RecordMarketDatasetResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        validate_request(&request, &observation)?;
        let pending_failure = take_writer_failure();
        let common_root = validate_common_root(&request.common_root)?;
        if common_root.exists() && !common_root.is_dir() {
            return Err(write_failure(
                "dataset common root is not a directory",
                &common_root,
                io::Error::new(
                    io::ErrorKind::NotADirectory,
                    "common root is not a directory",
                ),
            ));
        }
        let recorded_at = format_rfc3339_millis(now_unix_millis());
        let capture = DatasetWriteCapture {
            observation: observation.clone(),
            common_root,
            recorded_at,
            market: entry.committed.market.clone(),
            company_day: entry.committed.company_day.clone(),
        };
        let dataset_root = dataset_root(&capture.common_root);
        let manifest_path = dataset_root.join(MANIFEST_FILE);
        let observation_path = observation_path(&dataset_root, &observation);

        // 重复 tick 的原文校验很便宜且不常发生，保持在调用线程同步完成，
        // 这样重放与冲突仍可立即返回稳定错误。首次落盘则交给后台写入线程。
        if observation_path.exists() {
            let document =
                build_document(&capture.market, &capture.observation, &capture.recorded_at)?;
            let existing_bytes = validate_existing_document(&observation_path, &document)?;
            let manifest_written = ensure_manifest(&manifest_path, &capture.recorded_at)?;
            let company_day = match capture.company_day.as_deref() {
                Some(shared) => Some(shared.snapshot().map_err(|error| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-COMPANY-DAY",
                        format!("dataset company snapshot: {error}"),
                    )
                })?),
                None => None,
            };
            record_company_disruption_dataset(
                &capture.market,
                company_day,
                &capture.observation,
                &capture.common_root,
                &capture.recorded_at,
            )?;
            return Ok((
                observation.clone(),
                STATUS_REPLAYED,
                result(
                    &observation,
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
                )?,
            ));
        }

        let record_count = capture.market.clock().lanes().markets().len();
        let queued_result = result(
            &observation,
            &DatasetPaths {
                dataset_root: &dataset_root,
                manifest_path: &manifest_path,
                observation_path: &observation_path,
            },
            DatasetWriteSummary {
                outcome: STATUS_QUEUED,
                already_recorded: false,
                record_count,
                observation_bytes: 0,
                manifest_written: false,
            },
        )?;
        enqueue_dataset_write(capture)?;
        if let Some((code, detail)) = pending_failure {
            return Err(LiveFailure::diagnostic(code, detail));
        }
        Ok((observation, STATUS_PROJECTED, queued_result))
    })
}

struct DatasetWriteCapture {
    observation: Observation,
    common_root: PathBuf,
    recorded_at: String,
    market: Arc<LiveMarketStateV1>,
    company_day: Option<Arc<super::SharedCompanyDayDomain>>,
}

struct DatasetWriteJob {
    capture: DatasetWriteCapture,
}

struct DatasetWriterState {
    jobs: VecDeque<DatasetWriteJob>,
    queued: u64,
    completed: u64,
    failures: VecDeque<(&'static str, String)>,
    #[cfg(test)]
    completed_results: VecDeque<RecordMarketDatasetResult>,
}

struct DatasetWriterShared {
    state: Mutex<DatasetWriterState>,
    ready: Condvar,
}

static DATASET_WRITER: OnceLock<DatasetWriterShared> = OnceLock::new();
static DATASET_WRITER_STARTED: OnceLock<bool> = OnceLock::new();

fn dataset_writer_shared() -> &'static DatasetWriterShared {
    DATASET_WRITER.get_or_init(|| DatasetWriterShared {
        state: Mutex::new(DatasetWriterState {
            jobs: VecDeque::new(),
            queued: 0,
            completed: 0,
            failures: VecDeque::new(),
            #[cfg(test)]
            completed_results: VecDeque::new(),
        }),
        ready: Condvar::new(),
    })
}

fn ensure_dataset_writer_started() -> Result<(), LiveFailure> {
    let started = *DATASET_WRITER_STARTED.get_or_init(|| {
        let shared = dataset_writer_shared();
        std::thread::Builder::new()
            .name("sxb-dataset-writer".to_owned())
            .spawn(move || dataset_writer_loop(shared))
            .is_ok()
    });
    if started {
        Ok(())
    } else {
        Err(LiveFailure::diagnostic(
            "SXB-DATASET-WRITE",
            "dataset writer thread could not be started",
        ))
    }
}

fn enqueue_dataset_write(capture: DatasetWriteCapture) -> Result<(), LiveFailure> {
    ensure_dataset_writer_started()?;
    let shared = dataset_writer_shared();
    let mut state = shared
        .state
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    state.queued = state.queued.checked_add(1).ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DATASET-OVERFLOW", "dataset queue sequence exceeds u64")
    })?;
    state.jobs.push_back(DatasetWriteJob { capture });
    shared.ready.notify_one();
    Ok(())
}

fn take_writer_failure() -> Option<(&'static str, String)> {
    let shared = dataset_writer_shared();
    let mut state = shared
        .state
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    state.failures.pop_front()
}

#[cfg(test)]
fn flush_market_dataset_writer_for_tests(
) -> Result<Vec<RecordMarketDatasetResult>, Box<dyn std::error::Error>> {
    use std::time::{Duration, Instant};

    let shared = dataset_writer_shared();
    let target = {
        let state = shared
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.queued
    };
    let deadline = Instant::now() + Duration::from_secs(30);
    let mut state = shared
        .state
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    while state.completed < target {
        let remaining = deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() {
            return Err("timed out waiting for dataset writer".into());
        }
        let (next, _) = shared
            .ready
            .wait_timeout(state, remaining)
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state = next;
    }
    if let Some((code, detail)) = state.failures.pop_front() {
        return Err(format!("dataset writer failed: {code}: {detail}").into());
    }
    Ok(state.completed_results.drain(..).collect())
}

fn dataset_writer_loop(shared: &'static DatasetWriterShared) {
    loop {
        let job = {
            let mut state = shared
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            loop {
                if let Some(job) = state.jobs.pop_front() {
                    break job;
                }
                state = shared
                    .ready
                    .wait(state)
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
            }
        };
        let outcome = execute_dataset_job(job.capture);
        let mut state = shared
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        match outcome {
            Ok(result) => {
                #[cfg(test)]
                state.completed_results.push_back(result);
                #[cfg(not(test))]
                let _ = result;
            }
            Err(failure) => {
                eprintln!(
                    "[SXB][DATASET] {}: {}",
                    failure.code,
                    failure.diagnostic.as_deref().unwrap_or("unknown failure")
                );
                state
                    .failures
                    .push_back((failure.code, failure.diagnostic.unwrap_or_default()));
            }
        }
        state.completed = state.completed.saturating_add(1);
        shared.ready.notify_all();
    }
}

fn execute_dataset_job(
    capture: DatasetWriteCapture,
) -> Result<RecordMarketDatasetResult, LiveFailure> {
    let dataset_root = dataset_root(&capture.common_root);
    let manifest_path = dataset_root.join(MANIFEST_FILE);
    let observation_path = observation_path(&dataset_root, &capture.observation);
    let document = build_document(&capture.market, &capture.observation, &capture.recorded_at)?;
    fs::create_dir_all(&dataset_root)
        .map_err(|error| write_failure("create dataset directory", &dataset_root, error))?;
    if observation_path.exists() {
        let existing_bytes = validate_existing_document(&observation_path, &document)?;
        let manifest_written = ensure_manifest(&manifest_path, &capture.recorded_at)?;
        let company_day = match capture.company_day.as_deref() {
            Some(shared) => Some(shared.snapshot().map_err(|error| {
                LiveFailure::diagnostic(
                    "SXB-LIVE-COMPANY-DAY",
                    format!("dataset company snapshot: {error}"),
                )
            })?),
            None => None,
        };
        record_company_disruption_dataset(
            &capture.market,
            company_day,
            &capture.observation,
            &capture.common_root,
            &capture.recorded_at,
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
    let manifest_written = ensure_manifest(&manifest_path, &capture.recorded_at)?;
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
    let company_day = match capture.company_day.as_deref() {
        Some(shared) => Some(shared.snapshot().map_err(|error| {
            LiveFailure::diagnostic(
                "SXB-LIVE-COMPANY-DAY",
                format!("dataset company snapshot: {error}"),
            )
        })?),
        None => None,
    };
    record_company_disruption_dataset(
        &capture.market,
        company_day,
        &capture.observation,
        &capture.common_root,
        &capture.recorded_at,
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
    company_day: Option<&CompanyDaySnapshotV1>,
    observation: &Observation,
    common_root: &Path,
    recorded_at: &str,
) -> Result<(), LiveFailure> {
    let Some(snapshot) = company_day else {
        return Ok(());
    };
    if snapshot.lifecycle().states().is_empty() {
        return Ok(());
    }
    let market = market_state.view();
    let mut clean_marks = BTreeMap::new();
    for (instrument_id, lane) in market.clock().lanes().markets() {
        clean_marks.insert(instrument_id.as_str(), lane.snapshot().clean_mark().raw());
    }
    let document =
        build_company_disruption_document(observation, snapshot, &clean_marks, recorded_at)?;
    let dataset_root = common_root.join(COMPANY_DISRUPTION_DATASET_RELATIVE_ROOT);
    let manifest_path = dataset_root.join(MANIFEST_FILE);
    let observation_path = observation_path(&dataset_root, observation);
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
    snapshot: &CompanyDaySnapshotV1,
    clean_marks: &BTreeMap<&str, i64>,
    recorded_at: &str,
) -> Result<CompanyDisruptionDatasetDocument, LiveFailure> {
    let baseline = snapshot.shutdown_baseline();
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
    let mut records = Vec::with_capacity(snapshot.lifecycle().states().len());
    for state in snapshot.lifecycle().states() {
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
            clean_mark_raw: clean_marks.get(instrument_id.as_str()).copied(),
            company_state_hash: state.state_hash().to_owned(),
            shutdown_baseline_state_hash: baseline_state_hash.clone(),
            last_valid_observation_day: (last_valid >= 0).then_some(last_valid),
        });
    }
    records.sort_by(|left, right| left.company_id.cmp(&right.company_id));
    Ok(CompanyDisruptionDatasetDocument {
        schema_version: SCHEMA_VERSION,
        dataset: COMPANY_DISRUPTION_DATASET_ID,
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
    if !request.developer_mode {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-DISABLED",
            "market dataset recording requires developerMode",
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

fn validate_common_root(value: &str) -> Result<PathBuf, LiveFailure> {
    if value.trim().is_empty() || value.contains('\0') {
        return Err(LiveFailure::diagnostic(
            "SXB-DATASET-ROOT",
            "commonRoot must be a non-empty absolute path",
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
            "commonRoot must be an absolute path without parent traversal",
        ));
    }
    Ok(path)
}

fn dataset_root(common_root: &Path) -> PathBuf {
    common_root.join(DATASET_RELATIVE_ROOT)
}

fn observation_path(dataset_root: &Path, observation: &Observation) -> PathBuf {
    dataset_root.join(format!(
        "observations-{}-{}-{}.json",
        safe_token(&observation.generation),
        observation.day_id,
        observation.tick
    ))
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
        )?);
    }
    Ok(MarketDatasetDocument {
        schema_version: SCHEMA_VERSION,
        dataset: DATASET_ID,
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
        participant: participant.map(build_participant_record).transpose()?,
    })
}

fn build_participant_record(
    context: &ParticipantMarketContextV1,
) -> Result<MarketDatasetParticipant, LiveFailure> {
    let open = context.open_input();
    let state = context.flow_state();
    let policy = context.flow_policy();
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
    // 数据集是开发模式下的非权威遥测，不做每文件同步刷盘；仅保留原子替换，
    // 避免每日主线程为几十 KB 到数百 KB 的观察文件承担 ms 级设备同步等待。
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
    const PARTICIPANT_NUMERIC_FIELDS: [&str; 21] = [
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
        "attentionPpm",
        "liquidityStressPpm",
        "borrowSupplyHintUnits",
    ];
    const PARTICIPANT_FIELDS: [&str; 33] = [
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

    fn internal_request(root: &Path, observation: &Observation) -> RecordMarketDatasetRequest {
        RecordMarketDatasetRequest {
            schema_version: SCHEMA_VERSION,
            common_root: root.to_string_lossy().into_owned(),
            expected_generation: observation.generation.clone(),
            expected_sequence: observation.sequence,
            expected_day_id: observation.day_id,
            expected_tick: observation.tick,
            developer_mode: true,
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
        request
    }

    fn participant_fixture() -> Result<ParticipantMarketContextV1, Box<dyn std::error::Error>> {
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
            RatePpm::from_ppm(3_000)?,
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
    fn typed_record_writes_complete_document_manifest_and_is_idempotent(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        let root = temp_root("complete")?;
        let request = wire_request(&root, &observation);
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
        let observation_path = PathBuf::from(
            result
                .observation_path
                .as_deref()
                .ok_or("observationPath is missing")?,
        );
        let completed = super::flush_market_dataset_writer_for_tests()?;
        let written = completed
            .iter()
            .find(|entry| {
                result.observation_path.as_deref() == Some(entry.observation_path.as_str())
            })
            .ok_or("background dataset result is missing")?;
        assert_eq!(written.outcome, STATUS_RECORDED);
        assert!(!written.already_recorded);
        assert!(written.manifest_written);
        assert_eq!(written.record_count, 2);
        assert!(written.observation_bytes > 0);
        let manifest_path = PathBuf::from(
            result
                .manifest_path
                .as_deref()
                .ok_or("manifestPath is missing")?,
        );
        let document: Value = serde_json::from_slice(&fs::read(&observation_path)?)?;
        assert_eq!(document["schemaVersion"], 1);
        assert_eq!(document["dataset"], DATASET_ID);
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
        assert_eq!(manifest["format"], MANIFEST_FORMAT);
        assert_eq!(manifest["records"], MANIFEST_RECORDS);
        let first_bytes = fs::read(&observation_path)?;
        let second = super::invoke_op_158_live(handle_id, &request)
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.detail))?;
        assert_eq!(
            second.status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::REPLAYED
        );
        let sxb_protocol::OperationResultHighT::SxbOp158RecordMarketDatasetResultV1(second_result) =
            second.high_result
        else {
            return Err("unexpected ABI158 replay result variant".into());
        };
        assert!(second_result.already_recorded);
        assert_eq!(
            second_result.outcome.as_deref(),
            Some(STATUS_ALREADY_RECORDED)
        );
        assert!(!second_result.manifest_written);
        assert_eq!(first_bytes, fs::read(&observation_path)?);
        let _ = fs::remove_dir_all(root);
        Ok(())
    }

    #[test]
    fn participant_and_source_signal_serialize_closed_legacy_camel_case_fields(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let context = participant_fixture()?;
        let participant = build_participant_record(&context)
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
        assert_eq!(numeric_keys, 21);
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
    fn modified_existing_observation_returns_conflict_without_overwrite(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|error| error.into_inner());
        let (handle_id, observation) = initialized_handle()?;
        let root = temp_root("conflict")?;
        let request = internal_request(&root, &observation);
        let first = op_158_record_market_dataset_live_typed(handle_id, request.clone())
            .map_err(|failure| format!("{}: {:?}", failure.code, failure.diagnostic))?;
        let observation_path = PathBuf::from(first.2.observation_path);
        super::flush_market_dataset_writer_for_tests()?;
        let mut document: Value = serde_json::from_slice(&fs::read(&observation_path)?)?;
        let record = document["records"]
            .as_array_mut()
            .and_then(|records| records.first_mut())
            .ok_or("observation record is missing")?;
        record["cleanMarkRaw"] = serde_json::json!(1);
        let modified = serde_json::to_vec_pretty(&document)?;
        fs::write(&observation_path, &modified)?;

        let failure = op_158_record_market_dataset_live_typed(handle_id, request)
            .expect_err("modified observation must conflict");
        assert_eq!(failure.code, "SXB-DATASET-CONFLICT");
        assert_eq!(fs::read(&observation_path)?, modified);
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
        let root = temp_root("blocked")?;
        let blocked = root.join("not-a-directory");
        fs::write(&blocked, b"blocked")?;
        let request = internal_request(&blocked, &observation);
        let failure = op_158_record_market_dataset_live_typed(handle_id, request)
            .expect_err("blocked root must fail");
        assert_eq!(failure.code, "SXB-DATASET-WRITE");
        assert!(fs::metadata(&blocked)?.is_file());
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
