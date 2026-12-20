//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/wallet_effect.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   以生产 `WalletEffectSpineV1` 为唯一钱包副作用状态机，提供固定 seed、受控逻辑时钟和
//!   故障计划驱动的宿主动作、回调批次、候选提交、补偿请求与进程内崩溃边界仿真；独立 oracle
//!   记录外部钱包效果、补偿与提交事实，并将不变量和生产 spine 状态进行对照。
//!
//! 边界与不变量：
//!   所有业务状态转换都调用 `WalletEffectSpineV1` 的公开方法，本模块不派生 operationId、
//!   idempotency token、attemptId 或请求指纹，也不复制完整状态转换表。宿主动作和显式补偿动作
//!   最多请求一次，候选只可在生产状态机接受 Confirmed 后提交且最多尝试一次；Failed 或 Unknown
//!   不会由 oracle 自动生成补偿或提交。固定 seed 的脚本、时钟推进、回调重复/乱序和每个状态
//!   摘要共同决定累积轨迹。
//!
//! 失败与恢复语义：
//!   操作被生产状态机拒绝时保持原状态并记录结构化错误码；提交失败和 panic 由生产状态机进入
//!   `RECOVERY_REQUIRED`。崩溃故障触发后驱动拒绝普通命令，显式恢复只对仍在途的 Requested 或
//!   CompensationRequested 调用生产 `mark_result_unknown`，其余状态保留已发生的明确结果，不能
//!   重启已请求的宿主动作或撤销已提交候选。
//!
//! 线程与生命周期：
//!   驱动、oracle 和故障注入器均由调用方单线程独占，不使用后台线程、全局可变状态、文件、
//!   系统时间、系统随机源、游戏、JNI 或 Java；所有序列仅驻留内存。
//!
//! 已知风险：
//!   SXB-LIMITATION：崩溃注入只模拟进程内不可继续执行后的恢复决策，不编码或重建生产 spine；
//!   真实进程丢失后的恢复仍需由外层持久化日志和宿主 API 证据另行验证。
//!
//! 最近修改：2026-12-20 16:17:21 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::clock::ControlledClock;
use crate::error::SimError;
use crate::fault::{CallbackDispatcher, DeliveredCallback, FaultInjector, FaultPlan, FaultPoint};
use crate::hash::{hash_command, hash_state, HashDigest, TrajectoryHash};
use crate::oracle::OracleViolation;
use crate::rng::{Seed, SplitMix64, StableNoise};
use sxb_application::{
    WalletEffectCallbackDispositionV1, WalletEffectCallbackOutcomeV1, WalletEffectCallbackV1,
    WalletEffectCommitErrorV1, WalletEffectErrorCodeV1, WalletEffectSpineV1, WalletEffectStateV1,
};

const WALLET_EFFECT_COMMAND_STREAM: &str = "sxb-sim.wallet-effect.commands.v1";
const GENERATED_COMMAND_KIND_COUNT: u64 = 12;
const GENERATED_CALLBACK_OUTCOME_COUNT: u64 = 4;
const GENERATED_PAIR_START: u64 = 5;
const GENERATED_PAIR_END: u64 = 7;
const GENERATED_COMMIT_SUCCESS: u64 = 8;
const GENERATED_COMMIT_FAILURE: u64 = 9;
const GENERATED_COMPENSATION_REQUEST: u64 = 10;
const GENERATED_UNKNOWN_RESULT: u64 = 11;
const WALLET_STATE_ENCODING_VERSION: u8 = 2;

/// 钱包副作用仿真可注入的确定性故障检查点。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub enum WalletEffectFaultPointV1 {
    /// 请求宿主动作前触发崩溃边界。
    BeforeHostEffect,
    /// 生产 spine 接受宿主动作请求后触发崩溃边界。
    AfterHostEffect,
    /// 交付一批回调前触发崩溃边界。
    BeforeCallbacks,
    /// 一批回调全部应用后触发崩溃边界。
    AfterCallbacks,
    /// 调用候选提交前触发崩溃边界。
    BeforeCapacityCommit,
    /// 候选提交返回、失败或 panic 被生产状态机处理后触发崩溃边界。
    AfterCapacityCommit,
    /// 请求显式补偿前触发崩溃边界。
    BeforeCompensation,
    /// 生产 spine 接受显式补偿请求后触发崩溃边界。
    AfterCompensation,
    /// 标记宿主结果未知前触发崩溃边界。
    BeforeUnknownResult,
    /// 标记宿主结果未知后触发崩溃边界。
    AfterUnknownResult,
    /// 下一次回调批次向第一条交付插入一次重复回调。
    CallbackDuplicate,
    /// 下一次回调批次按逆序交付。
    CallbackOutOfOrder,
}

impl WalletEffectFaultPointV1 {
    /// 返回用于崩溃记录和状态摘要的稳定名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::BeforeHostEffect => "BEFORE_HOST_EFFECT",
            Self::AfterHostEffect => "AFTER_HOST_EFFECT",
            Self::BeforeCallbacks => "BEFORE_CALLBACKS",
            Self::AfterCallbacks => "AFTER_CALLBACKS",
            Self::BeforeCapacityCommit => "BEFORE_CAPACITY_COMMIT",
            Self::AfterCapacityCommit => "AFTER_CAPACITY_COMMIT",
            Self::BeforeCompensation => "BEFORE_COMPENSATION",
            Self::AfterCompensation => "AFTER_COMPENSATION",
            Self::BeforeUnknownResult => "BEFORE_UNKNOWN_RESULT",
            Self::AfterUnknownResult => "AFTER_UNKNOWN_RESULT",
            Self::CallbackDuplicate => "CALLBACK_DUPLICATE",
            Self::CallbackOutOfOrder => "CALLBACK_OUT_OF_ORDER",
        }
    }

    fn callback_fault(self) -> Option<FaultPoint> {
        match self {
            Self::CallbackDuplicate => Some(FaultPoint::CallbackDuplicate),
            Self::CallbackOutOfOrder => Some(FaultPoint::CallbackOutOfOrder),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct WalletEffectCrashDirectiveV1 {
    step: u64,
    point: WalletEffectFaultPointV1,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct WalletEffectCrashFaultStateV1 {
    step: u64,
    point: WalletEffectFaultPointV1,
    fired: bool,
}

/// 钱包副作用仿真的显式一次性故障计划。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct WalletEffectFaultPlanV1 {
    callback_faults: FaultPlan,
    crash_directives: Vec<WalletEffectCrashDirectiveV1>,
}

impl WalletEffectFaultPlanV1 {
    /// 创建空故障计划。
    #[must_use]
    pub const fn new() -> Self {
        Self {
            callback_faults: FaultPlan::new(),
            crash_directives: Vec::new(),
        }
    }

    /// 返回已登记的故障总数。
    #[must_use]
    pub fn len(&self) -> usize {
        self.callback_faults
            .len()
            .saturating_add(self.crash_directives.len())
    }

    /// 判断故障计划是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// 在指定仿真步登记一次性故障；重复登记返回错误。
    pub fn schedule(&mut self, step: u64, point: WalletEffectFaultPointV1) -> Result<(), SimError> {
        if let Some(callback_point) = point.callback_fault() {
            return self.callback_faults.schedule(step, callback_point);
        }
        if self
            .crash_directives
            .iter()
            .any(|directive| directive.step == step && directive.point == point)
        {
            return Err(SimError::InvalidConfiguration(
                "duplicate wallet effect crash fault directive",
            ));
        }
        self.crash_directives
            .push(WalletEffectCrashDirectiveV1 { step, point });
        Ok(())
    }

    fn into_injector(self) -> WalletEffectFaultInjectorV1 {
        WalletEffectFaultInjectorV1 {
            callback_faults: self.callback_faults.into_injector(),
            crash_states: self
                .crash_directives
                .into_iter()
                .map(|directive| WalletEffectCrashFaultStateV1 {
                    step: directive.step,
                    point: directive.point,
                    fired: false,
                })
                .collect(),
        }
    }
}

#[derive(Clone, Debug)]
struct WalletEffectFaultInjectorV1 {
    callback_faults: FaultInjector,
    crash_states: Vec<WalletEffectCrashFaultStateV1>,
}

impl WalletEffectFaultInjectorV1 {
    fn check_crash(&mut self, step: u64, point: WalletEffectFaultPointV1) -> bool {
        for directive in &mut self.crash_states {
            if !directive.fired && directive.step == step && directive.point == point {
                directive.fired = true;
                return true;
            }
        }
        false
    }

    fn remaining(&self) -> usize {
        let unfired = self
            .crash_states
            .iter()
            .filter(|directive| !directive.fired)
            .count();
        self.callback_faults.remaining().saturating_add(unfired)
    }
}

/// 候选提交仿真要注入的宿主结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Hash)]
pub enum WalletEffectCommitModeV1 {
    /// 宿主候选提交返回成功。
    Success,
    /// 宿主候选提交返回显式失败。
    Failure,
    /// 宿主候选提交发生 panic，由生产 `WalletEffectSpineV1` 捕获并进入恢复锁。
    Panic,
}

/// 生产钱包副作用状态机的确定性仿真命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum WalletEffectSimulationCommandV1 {
    /// 请求生产 spine 发出一次宿主动作。
    RequestHostEffect,
    /// 按给定顺序交付一组宿主结果回调；非空，对应故障计划可反转或复制首项。
    DeliverCallbacks {
        /// 本批交付的宿主回调结果。
        outcomes: Vec<WalletEffectCallbackOutcomeV1>,
    },
    /// 按指定宿主结果尝试提交已确认候选。
    CommitCapacity(WalletEffectCommitModeV1),
    /// 请求生产 spine 发出一次显式补偿动作。
    RequestCompensation,
    /// 记录宿主当前无法给出可判定结果。
    MarkResultUnknown,
    /// 结束当前崩溃边界并执行冻结的恢复策略。
    RecoverFromCrash,
}

impl WalletEffectSimulationCommandV1 {
    fn before_crash_point(&self) -> Option<WalletEffectFaultPointV1> {
        match self {
            Self::RequestHostEffect => Some(WalletEffectFaultPointV1::BeforeHostEffect),
            Self::DeliverCallbacks { .. } => Some(WalletEffectFaultPointV1::BeforeCallbacks),
            Self::CommitCapacity(_) => Some(WalletEffectFaultPointV1::BeforeCapacityCommit),
            Self::RequestCompensation => Some(WalletEffectFaultPointV1::BeforeCompensation),
            Self::MarkResultUnknown => Some(WalletEffectFaultPointV1::BeforeUnknownResult),
            Self::RecoverFromCrash => None,
        }
    }

    fn after_crash_point(&self) -> Option<WalletEffectFaultPointV1> {
        match self {
            Self::RequestHostEffect => Some(WalletEffectFaultPointV1::AfterHostEffect),
            Self::DeliverCallbacks { .. } => Some(WalletEffectFaultPointV1::AfterCallbacks),
            Self::CommitCapacity(_) => Some(WalletEffectFaultPointV1::AfterCapacityCommit),
            Self::RequestCompensation => Some(WalletEffectFaultPointV1::AfterCompensation),
            Self::MarkResultUnknown => Some(WalletEffectFaultPointV1::AfterUnknownResult),
            Self::RecoverFromCrash => None,
        }
    }

    fn encode(&self) -> Vec<u8> {
        let mut output = Vec::new();
        match self {
            Self::RequestHostEffect => output.push(1),
            Self::DeliverCallbacks { outcomes } => {
                output.push(2);
                let count = u64::try_from(outcomes.len()).unwrap_or(u64::MAX);
                output.extend_from_slice(&count.to_be_bytes());
                for outcome in outcomes {
                    output.push(callback_outcome_tag(*outcome));
                }
            }
            Self::CommitCapacity(mode) => {
                output.push(3);
                output.push(match mode {
                    WalletEffectCommitModeV1::Success => 0,
                    WalletEffectCommitModeV1::Failure => 1,
                    WalletEffectCommitModeV1::Panic => 2,
                });
            }
            Self::RequestCompensation => output.push(4),
            Self::MarkResultUnknown => output.push(5),
            Self::RecoverFromCrash => output.push(6),
        }
        output
    }
}

fn callback_outcome_tag(outcome: WalletEffectCallbackOutcomeV1) -> u8 {
    match outcome {
        WalletEffectCallbackOutcomeV1::Confirmed => 0,
        WalletEffectCallbackOutcomeV1::Failed => 1,
        WalletEffectCallbackOutcomeV1::Unknown => 2,
        WalletEffectCallbackOutcomeV1::Compensated => 3,
    }
}

/// 一条回调在进入生产状态机后的处理结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum WalletEffectCallbackResultV1 {
    /// 回调推进或锁定了生产状态。
    Applied,
    /// 重复回调未改变已记录结果。
    DuplicateIgnored,
    /// 生产状态机以稳定错误码拒绝回调且未改变状态。
    Rejected(WalletEffectErrorCodeV1),
}

/// 故障计划交付的一条回调及其稳定处理结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct WalletEffectCallbackReceiptV1 {
    /// 回调在本批次中的稳定身份。
    pub callback_id: u64,
    /// 调度器分配的严格递增交付序号。
    pub ordinal: u64,
    /// 回调携带的宿主结果。
    pub outcome: WalletEffectCallbackOutcomeV1,
    /// 生产状态机对本次交付的处理结果。
    pub result: WalletEffectCallbackResultV1,
    /// 该项是否由故障计划复制产生。
    pub duplicate_delivery: bool,
    /// 该项是否处于故障计划反转的批次中。
    pub reordered_delivery: bool,
}

/// 单个仿真步中普通操作的结构化结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum WalletEffectStepOutcomeV1 {
    /// 崩溃检查点在操作应用前命中，本步没有改变生产 spine。
    NotApplied,
    /// 生产 spine 接受了一次宿主动作请求。
    HostEffectRequested,
    /// 生产 spine 拒绝了宿主动作请求。
    HostEffectRejected(WalletEffectErrorCodeV1),
    /// 回调批次已按故障计划交付，逐项结果见回执列表。
    CallbacksDelivered,
    /// 候选提交成功。
    CapacityCommitted,
    /// 候选提交返回显式失败并进入恢复锁。
    CapacityCommitFailed,
    /// 候选提交发生 panic，由生产状态机捕获并进入恢复锁。
    CapacityCommitPanicked,
    /// 生产 spine 拒绝候选提交且未消费候选。
    CapacityCommitRejected(WalletEffectErrorCodeV1),
    /// 生产 spine 接受一次显式补偿请求。
    CompensationRequested,
    /// 生产 spine 拒绝补偿请求。
    CompensationRejected(WalletEffectErrorCodeV1),
    /// 未知结果被生产状态机应用或按重复处理。
    UnknownMarked(WalletEffectCallbackDispositionV1),
    /// 生产 spine 拒绝标记未知结果。
    UnknownRejected(WalletEffectErrorCodeV1),
    /// 崩溃边界已解除并完成确定性恢复。
    Recovered {
        /// 恢复是否因仍在途的宿主/补偿动作而向生产状态机记录未知结果。
        unknown_recorded: bool,
    },
}

/// 仿真故障命中的崩溃边界记录。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct WalletEffectCrashRecordV1 {
    /// 触发崩溃的仿真步。
    pub step: u64,
    /// 触发时的受控逻辑时钟。
    pub clock_now: u64,
    /// 命中的故障检查点。
    pub point: WalletEffectFaultPointV1,
}

/// 钱包副作用仿真单步的完整确定性回执。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectStepReceiptV1 {
    /// 本步序号。
    pub step: u64,
    /// 本步使用的受控逻辑 tick。
    pub clock_now: u64,
    /// 本步执行的确定性命令。
    pub command: WalletEffectSimulationCommandV1,
    /// 本步开始前生产 spine 的状态。
    pub before_state: WalletEffectStateV1,
    /// 本步结束后生产 spine 的状态。
    pub after_state: WalletEffectStateV1,
    /// 普通操作的结构化结果。
    pub outcome: WalletEffectStepOutcomeV1,
    /// 本步按调度顺序交付的回调结果。
    pub callbacks: Vec<WalletEffectCallbackReceiptV1>,
    /// 成功请求补偿时由生产 spine 返回的稳定 compensationId。
    pub compensation_id: Option<String>,
    /// 成功请求补偿时由生产 spine 返回的补偿幂等 token。
    pub compensation_token: Option<String>,
    /// 本步触发的崩溃记录；普通执行时为 `None`。
    pub crash: Option<WalletEffectCrashRecordV1>,
    /// 本步恢复并解除的崩溃记录；恢复命令时为 `Some`。
    pub recovered_crash: Option<WalletEffectCrashRecordV1>,
    /// 本步开始前的状态摘要。
    pub previous_state_hash: HashDigest,
    /// 本步提交后的状态摘要。
    pub state_hash: HashDigest,
    /// 本步提交后的累积轨迹摘要。
    pub trajectory_hash: TrajectoryHash,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct WalletEffectSpineSnapshotV1 {
    state: WalletEffectStateV1,
    candidate_present: bool,
    capacity_commit_attempted: bool,
    capacity_committed: bool,
    compensation_requested: bool,
    compensation_evidence_seen: bool,
}

fn snapshot_spine<C>(spine: &WalletEffectSpineV1<C>) -> WalletEffectSpineSnapshotV1 {
    WalletEffectSpineSnapshotV1 {
        state: spine.state(),
        candidate_present: spine.frozen_candidate().is_some(),
        capacity_commit_attempted: spine.capacity_commit_attempted(),
        capacity_committed: spine.capacity_committed(),
        compensation_requested: spine.compensation_requested(),
        compensation_evidence_seen: spine.compensation_evidence_seen(),
    }
}

/// 与生产钱包副作用状态机分离的外部事实和计数 oracle。
///
/// oracle 只记录生产 spine 已接受的外部请求、明确回调结果、提交结果和恢复进入次数；身份字符串
/// 直接取自生产候选，不重新计算任何 operationId、token、attemptId 或请求指纹。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectOracleV1 {
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    external_wallet_effect_count: u32,
    external_compensation_count: u32,
    capacity_commit_attempt_count: u32,
    capacity_commit_success_count: u32,
    confirmed_callback_count: u32,
    failed_callback_count: u32,
    unknown_result_count: u32,
    compensated_callback_count: u32,
    contradictory_callback_count: u32,
    recovery_entry_count: u32,
    duplicate_callback_count: u32,
    duplicate_delivery_count: u32,
    reordered_delivery_count: u32,
    callback_compensation_evidence_count: u32,
}

impl WalletEffectOracleV1 {
    /// 从生产候选捕获不可变身份基线并建立全零事实计数。
    #[must_use]
    pub fn new<C>(spine: &WalletEffectSpineV1<C>) -> Self {
        let effect = spine.effect();
        Self {
            operation_id: effect.operation_id().to_owned(),
            attempt_id: effect.attempt_id().to_owned(),
            idempotency_token: effect.idempotency_token().to_owned(),
            request_fingerprint: effect.request_fingerprint().to_owned(),
            external_wallet_effect_count: 0,
            external_compensation_count: 0,
            capacity_commit_attempt_count: 0,
            capacity_commit_success_count: 0,
            confirmed_callback_count: 0,
            failed_callback_count: 0,
            unknown_result_count: 0,
            compensated_callback_count: 0,
            contradictory_callback_count: 0,
            recovery_entry_count: 0,
            duplicate_callback_count: 0,
            duplicate_delivery_count: 0,
            reordered_delivery_count: 0,
            callback_compensation_evidence_count: 0,
        }
    }

    /// 返回 oracle 捕获的生产 operationId。
    #[must_use]
    pub fn operation_id(&self) -> &str {
        &self.operation_id
    }

    /// 返回 oracle 捕获的生产 attemptId。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回 oracle 捕获的生产幂等 token。
    #[must_use]
    pub fn idempotency_token(&self) -> &str {
        &self.idempotency_token
    }

    /// 返回 oracle 捕获的生产请求指纹。
    #[must_use]
    pub fn request_fingerprint(&self) -> &str {
        &self.request_fingerprint
    }

    /// 返回应由宿主执行的外部钱包效果请求次数。
    #[must_use]
    pub const fn external_wallet_effect_count(&self) -> u32 {
        self.external_wallet_effect_count
    }

    /// 返回应由宿主执行的显式补偿请求次数。
    #[must_use]
    pub const fn external_compensation_count(&self) -> u32 {
        self.external_compensation_count
    }

    /// 返回实际进入生产候选提交回调的次数。
    #[must_use]
    pub const fn capacity_commit_attempt_count(&self) -> u32 {
        self.capacity_commit_attempt_count
    }

    /// 返回候选提交成功的次数。
    #[must_use]
    pub const fn capacity_commit_success_count(&self) -> u32 {
        self.capacity_commit_success_count
    }

    /// 返回生产接受并应用 Confirmed 回调的次数。
    #[must_use]
    pub const fn confirmed_callback_count(&self) -> u32 {
        self.confirmed_callback_count
    }

    /// 返回生产接受并应用 Failed 回调的次数。
    #[must_use]
    pub const fn failed_callback_count(&self) -> u32 {
        self.failed_callback_count
    }

    /// 返回生产接受并应用的 Unknown 回调或显式未知标记次数。
    #[must_use]
    pub const fn unknown_result_count(&self) -> u32 {
        self.unknown_result_count
    }

    /// 返回生产接受并应用 Compensated 回调的次数。
    #[must_use]
    pub const fn compensated_callback_count(&self) -> u32 {
        self.compensated_callback_count
    }

    /// 返回与已记录终态或状态冲突的回调次数。
    #[must_use]
    pub const fn contradictory_callback_count(&self) -> u32 {
        self.contradictory_callback_count
    }

    /// 返回生产状态进入 `RECOVERY_REQUIRED` 的次数。
    #[must_use]
    pub const fn recovery_entry_count(&self) -> u32 {
        self.recovery_entry_count
    }

    /// 返回按重复回调处理的次数。
    #[must_use]
    pub const fn duplicate_callback_count(&self) -> u32 {
        self.duplicate_callback_count
    }

    /// 返回由故障计划实际注入的重复交付条数。
    #[must_use]
    pub const fn duplicate_delivery_count(&self) -> u32 {
        self.duplicate_delivery_count
    }

    /// 返回故障计划逆序批次实际交付的条数。
    #[must_use]
    pub const fn reordered_delivery_count(&self) -> u32 {
        self.reordered_delivery_count
    }

    /// 校验当前生产 spine 与 oracle 已记录事实和不变量一致。
    pub fn verify_spine<C>(&self, spine: &WalletEffectSpineV1<C>) -> Result<(), OracleViolation> {
        let effect = spine.effect();
        if effect.operation_id() != self.operation_id {
            return Err(oracle_error(
                "wallet_effect_identity_changed",
                "production operationId differs from the oracle baseline",
            ));
        }
        if effect.attempt_id() != self.attempt_id {
            return Err(oracle_error(
                "wallet_effect_identity_changed",
                "production attemptId differs from the oracle baseline",
            ));
        }
        if effect.idempotency_token() != self.idempotency_token {
            return Err(oracle_error(
                "wallet_effect_identity_changed",
                "production idempotency token differs from the oracle baseline",
            ));
        }
        if effect.request_fingerprint() != self.request_fingerprint {
            return Err(oracle_error(
                "wallet_effect_identity_changed",
                "production request fingerprint differs from the oracle baseline",
            ));
        }
        if self.external_wallet_effect_count > 1 {
            return Err(oracle_error(
                "wallet_effect_host_request_limit",
                "host effect was requested more than once",
            ));
        }
        if self.external_compensation_count > 1 {
            return Err(oracle_error(
                "wallet_effect_compensation_limit",
                "compensation was requested more than once",
            ));
        }
        if self.capacity_commit_attempt_count > 1 || self.capacity_commit_success_count > 1 {
            return Err(oracle_error(
                "wallet_effect_commit_limit",
                "candidate commit was attempted or succeeded more than once",
            ));
        }
        if self.capacity_commit_success_count > self.capacity_commit_attempt_count {
            return Err(oracle_error(
                "wallet_effect_commit_count_mismatch",
                "candidate commit success exceeds attempted commits",
            ));
        }

        let snapshot = snapshot_spine(spine);
        if snapshot.capacity_commit_attempted != (self.capacity_commit_attempt_count > 0) {
            return Err(oracle_error(
                "wallet_effect_commit_count_mismatch",
                "production commit-attempt flag disagrees with oracle count",
            ));
        }
        if snapshot.capacity_committed != (self.capacity_commit_success_count > 0) {
            return Err(oracle_error(
                "wallet_effect_commit_count_mismatch",
                "production committed flag disagrees with oracle count",
            ));
        }
        let expected_compensation_requested = self.external_compensation_count > 0;
        if snapshot.compensation_requested != expected_compensation_requested {
            return Err(oracle_error(
                "wallet_effect_compensation_mismatch",
                "production compensation flag disagrees with oracle evidence",
            ));
        }
        if snapshot.compensation_evidence_seen != (self.callback_compensation_evidence_count > 0) {
            return Err(oracle_error(
                "wallet_effect_compensation_evidence_mismatch",
                "production compensation evidence flag disagrees with accepted callbacks",
            ));
        }
        if snapshot.state == WalletEffectStateV1::Pending && self.external_wallet_effect_count != 0
        {
            return Err(oracle_error(
                "wallet_effect_host_request_mismatch",
                "pending state has a recorded host effect request",
            ));
        }
        if snapshot.state != WalletEffectStateV1::Pending && self.external_wallet_effect_count == 0
        {
            return Err(oracle_error(
                "wallet_effect_host_request_mismatch",
                "state advanced beyond pending without a host effect request",
            ));
        }
        if self.capacity_commit_attempt_count > 0 && self.confirmed_callback_count == 0 {
            return Err(oracle_error(
                "wallet_effect_commit_without_confirmation",
                "candidate commit was attempted without an explicit Confirmed callback",
            ));
        }
        if self.capacity_commit_attempt_count > 0 && self.external_wallet_effect_count == 0 {
            return Err(oracle_error(
                "wallet_effect_commit_without_host_request",
                "candidate commit was attempted before host effect request",
            ));
        }
        if snapshot.state == WalletEffectStateV1::Confirmed && self.confirmed_callback_count == 0 {
            return Err(oracle_error(
                "wallet_effect_state_confirmation_mismatch",
                "confirmed state lacks an applied Confirmed callback",
            ));
        }
        if snapshot.state == WalletEffectStateV1::Compensated
            && self.compensated_callback_count == 0
        {
            return Err(oracle_error(
                "wallet_effect_state_compensation_mismatch",
                "compensated state lacks an applied Compensated callback",
            ));
        }
        if snapshot.state == WalletEffectStateV1::CompensationRequested
            && self.external_compensation_count == 0
        {
            return Err(oracle_error(
                "wallet_effect_compensation_mismatch",
                "compensation-requested state lacks an explicit oracle request",
            ));
        }
        if snapshot.state == WalletEffectStateV1::CompensationRequested
            && snapshot.capacity_committed
        {
            return Err(oracle_error(
                "wallet_effect_committed_state_compensated",
                "committed capacity entered compensation-requested state",
            ));
        }
        if snapshot.state == WalletEffectStateV1::Failed {
            if self.failed_callback_count == 0 {
                return Err(oracle_error(
                    "wallet_effect_failed_state_mismatch",
                    "failed state lacks an applied Failed callback",
                ));
            }
            if self.capacity_commit_attempt_count > 0
                || self.external_compensation_count > 0
                || self.callback_compensation_evidence_count > 0
            {
                return Err(oracle_error(
                    "wallet_effect_failed_state_mismatch",
                    "failed state fabricated a commit or compensation",
                ));
            }
        }
        if snapshot.state == WalletEffectStateV1::RecoveryRequired
            && self.external_wallet_effect_count == 0
        {
            return Err(oracle_error(
                "wallet_effect_recovery_without_host_request",
                "recovery lock appeared before any host effect request",
            ));
        }
        if self.capacity_commit_success_count > 0
            && snapshot.state == WalletEffectStateV1::Compensated
        {
            return Err(oracle_error(
                "wallet_effect_committed_state_compensated",
                "committed capacity reached compensated terminal state",
            ));
        }
        let expected_candidate_present = self.capacity_commit_attempt_count == 0
            && snapshot.state != WalletEffectStateV1::Compensated;
        if snapshot.candidate_present != expected_candidate_present {
            return Err(oracle_error(
                "wallet_effect_candidate_mismatch",
                "production frozen candidate availability disagrees with oracle facts",
            ));
        }
        Ok(())
    }

    fn record_host_effect_result(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        after: WalletEffectSpineSnapshotV1,
        accepted: bool,
    ) -> Result<(), OracleViolation> {
        if accepted {
            increment_counter(
                &mut self.external_wallet_effect_count,
                "wallet_effect_host_request_overflow",
            )?;
            if after.state == WalletEffectStateV1::Pending {
                return Err(oracle_error(
                    "wallet_effect_host_request_state",
                    "accepted host effect request left spine in pending state",
                ));
            }
        } else {
            ensure_snapshot_unchanged(
                before,
                after,
                "wallet_effect_host_request_rejection_mutated_state",
            )?;
        }
        Ok(())
    }

    fn record_callback_result(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        after: WalletEffectSpineSnapshotV1,
        outcome: WalletEffectCallbackOutcomeV1,
        result: WalletEffectCallbackResultV1,
        duplicate_delivery: bool,
        reordered_delivery: bool,
    ) -> Result<(), OracleViolation> {
        if duplicate_delivery {
            increment_counter(
                &mut self.duplicate_delivery_count,
                "wallet_effect_duplicate_delivery_overflow",
            )?;
        }
        if reordered_delivery {
            increment_counter(
                &mut self.reordered_delivery_count,
                "wallet_effect_reordered_delivery_overflow",
            )?;
        }
        match result {
            WalletEffectCallbackResultV1::Applied => {
                match outcome {
                    WalletEffectCallbackOutcomeV1::Confirmed => increment_counter(
                        &mut self.confirmed_callback_count,
                        "wallet_effect_confirmed_callback_overflow",
                    )?,
                    WalletEffectCallbackOutcomeV1::Failed => increment_counter(
                        &mut self.failed_callback_count,
                        "wallet_effect_failed_callback_overflow",
                    )?,
                    WalletEffectCallbackOutcomeV1::Unknown => {
                        increment_counter(
                            &mut self.unknown_result_count,
                            "wallet_effect_unknown_result_overflow",
                        )?;
                        if after.state != WalletEffectStateV1::RecoveryRequired {
                            return Err(oracle_error(
                                "wallet_effect_unknown_result_state",
                                "applied Unknown callback did not enter recovery lock",
                            ));
                        }
                    }
                    WalletEffectCallbackOutcomeV1::Compensated => {
                        increment_counter(
                            &mut self.compensated_callback_count,
                            "wallet_effect_compensated_callback_overflow",
                        )?;
                        increment_counter(
                            &mut self.callback_compensation_evidence_count,
                            "wallet_effect_compensation_evidence_overflow",
                        )?;
                        let expected_state = if !before.capacity_committed
                            && before.compensation_requested
                            && matches!(
                                before.state,
                                WalletEffectStateV1::CompensationRequested
                                    | WalletEffectStateV1::RecoveryRequired
                            ) {
                            WalletEffectStateV1::Compensated
                        } else {
                            WalletEffectStateV1::RecoveryRequired
                        };
                        if after.state != expected_state {
                            return Err(oracle_error(
                                "wallet_effect_compensated_result_state",
                                "applied Compensated callback disagrees with commit evidence",
                            ));
                        }
                    }
                }
                if matches!(
                    before.state,
                    WalletEffectStateV1::Pending | WalletEffectStateV1::Compensated
                ) {
                    return Err(oracle_error(
                        "wallet_effect_callback_applied_in_terminal_state",
                        "production applied a callback from a non-applicable state",
                    ));
                }
            }
            WalletEffectCallbackResultV1::DuplicateIgnored => {
                increment_counter(
                    &mut self.duplicate_callback_count,
                    "wallet_effect_duplicate_callback_overflow",
                )?;
                ensure_snapshot_unchanged(
                    before,
                    after,
                    "wallet_effect_duplicate_callback_mutated_state",
                )?;
            }
            WalletEffectCallbackResultV1::Rejected(code) => {
                if code == WalletEffectErrorCodeV1::ContradictoryCallback {
                    increment_counter(
                        &mut self.contradictory_callback_count,
                        "wallet_effect_contradictory_callback_overflow",
                    )?;
                }
                ensure_snapshot_unchanged(
                    before,
                    after,
                    "wallet_effect_rejected_callback_mutated_state",
                )?;
            }
        }
        self.record_recovery_entry(before, after)
    }

    fn record_unknown_marker_result(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        after: WalletEffectSpineSnapshotV1,
        disposition: WalletEffectCallbackDispositionV1,
    ) -> Result<(), OracleViolation> {
        match disposition {
            WalletEffectCallbackDispositionV1::Applied => {
                increment_counter(
                    &mut self.unknown_result_count,
                    "wallet_effect_unknown_result_overflow",
                )?;
                if after.state != WalletEffectStateV1::RecoveryRequired {
                    return Err(oracle_error(
                        "wallet_effect_unknown_result_state",
                        "applied unknown marker did not enter recovery lock",
                    ));
                }
                self.record_recovery_entry(before, after)
            }
            WalletEffectCallbackDispositionV1::DuplicateIgnored => ensure_snapshot_unchanged(
                before,
                after,
                "wallet_effect_duplicate_unknown_mutated_state",
            ),
        }
    }

    fn record_unknown_rejection(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        after: WalletEffectSpineSnapshotV1,
        code: WalletEffectErrorCodeV1,
    ) -> Result<(), OracleViolation> {
        if code == WalletEffectErrorCodeV1::ContradictoryCallback {
            increment_counter(
                &mut self.contradictory_callback_count,
                "wallet_effect_contradictory_callback_overflow",
            )?;
        }
        ensure_snapshot_unchanged(
            before,
            after,
            "wallet_effect_rejected_unknown_mutated_state",
        )
    }

    fn record_commit_result(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        after: WalletEffectSpineSnapshotV1,
        observation: WalletEffectCommitObservationV1,
    ) -> Result<(), OracleViolation> {
        match observation {
            WalletEffectCommitObservationV1::Committed => {
                if self.confirmed_callback_count == 0 {
                    return Err(oracle_error(
                        "wallet_effect_commit_without_confirmation",
                        "candidate commit succeeded without an explicit Confirmed callback",
                    ));
                }
                if before.capacity_committed {
                    return Err(oracle_error(
                        "wallet_effect_commit_limit",
                        "candidate commit succeeded after an earlier commit",
                    ));
                }
                increment_counter(
                    &mut self.capacity_commit_attempt_count,
                    "wallet_effect_commit_attempt_overflow",
                )?;
                increment_counter(
                    &mut self.capacity_commit_success_count,
                    "wallet_effect_commit_success_overflow",
                )?;
                if !after.capacity_commit_attempted || !after.capacity_committed {
                    return Err(oracle_error(
                        "wallet_effect_commit_state_mismatch",
                        "successful commit flags are not recorded in production spine",
                    ));
                }
                if after.state != WalletEffectStateV1::Confirmed {
                    return Err(oracle_error(
                        "wallet_effect_commit_state_mismatch",
                        "successful commit did not retain confirmed state",
                    ));
                }
            }
            WalletEffectCommitObservationV1::Failed | WalletEffectCommitObservationV1::Panicked => {
                if self.confirmed_callback_count == 0 {
                    return Err(oracle_error(
                        "wallet_effect_commit_without_confirmation",
                        "candidate commit was attempted without an explicit Confirmed callback",
                    ));
                }
                increment_counter(
                    &mut self.capacity_commit_attempt_count,
                    "wallet_effect_commit_attempt_overflow",
                )?;
                if !after.capacity_commit_attempted || after.capacity_committed {
                    return Err(oracle_error(
                        "wallet_effect_commit_state_mismatch",
                        "failed commit did not preserve the fail-closed flags",
                    ));
                }
                if after.state != WalletEffectStateV1::RecoveryRequired {
                    return Err(oracle_error(
                        "wallet_effect_commit_state_mismatch",
                        "failed or panicked commit did not enter recovery lock",
                    ));
                }
                self.record_recovery_entry(before, after)?;
            }
            WalletEffectCommitObservationV1::Rejected(_) => ensure_snapshot_unchanged(
                before,
                after,
                "wallet_effect_rejected_commit_mutated_state",
            )?,
        }
        Ok(())
    }

    fn record_compensation_result(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        after: WalletEffectSpineSnapshotV1,
        accepted: bool,
    ) -> Result<(), OracleViolation> {
        if accepted {
            if before.capacity_committed {
                return Err(oracle_error(
                    "wallet_effect_committed_state_compensated",
                    "compensation was requested after capacity commit succeeded",
                ));
            }
            increment_counter(
                &mut self.external_compensation_count,
                "wallet_effect_compensation_request_overflow",
            )?;
            if after.state != WalletEffectStateV1::CompensationRequested
                || !after.compensation_requested
                || after.capacity_committed
            {
                return Err(oracle_error(
                    "wallet_effect_compensation_mismatch",
                    "accepted compensation request lacks production state evidence",
                ));
            }
        } else {
            ensure_snapshot_unchanged(
                before,
                after,
                "wallet_effect_rejected_compensation_mutated_state",
            )?;
        }
        Ok(())
    }

    fn record_recovery_entry(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        after: WalletEffectSpineSnapshotV1,
    ) -> Result<(), OracleViolation> {
        if before.state != WalletEffectStateV1::RecoveryRequired
            && after.state == WalletEffectStateV1::RecoveryRequired
        {
            increment_counter(
                &mut self.recovery_entry_count,
                "wallet_effect_recovery_entry_overflow",
            )?;
        }
        Ok(())
    }
}

fn ensure_snapshot_unchanged(
    before: WalletEffectSpineSnapshotV1,
    after: WalletEffectSpineSnapshotV1,
    code: &'static str,
) -> Result<(), OracleViolation> {
    if before != after {
        return Err(oracle_error(
            code,
            "a rejected production transition mutated observable spine state",
        ));
    }
    Ok(())
}

fn increment_counter(counter: &mut u32, code: &'static str) -> Result<(), OracleViolation> {
    *counter = counter
        .checked_add(1)
        .ok_or_else(|| oracle_error(code, "oracle counter overflow"))?;
    Ok(())
}

fn oracle_error(code: &'static str, detail: &'static str) -> OracleViolation {
    OracleViolation::new(code, detail)
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum WalletEffectCommitObservationV1 {
    Committed,
    Failed,
    Panicked,
    Rejected(WalletEffectErrorCodeV1),
}

/// 以生产 `WalletEffectSpineV1` 为唯一业务状态机的确定性钱包副作用仿真驱动。
#[derive(Debug)]
pub struct WalletEffectSimulatorV1<C> {
    seed: Seed,
    clock: ControlledClock,
    spine: WalletEffectSpineV1<C>,
    oracle: WalletEffectOracleV1,
    faults: WalletEffectFaultInjectorV1,
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
    last_step: u64,
    crash: Option<WalletEffectCrashRecordV1>,
}

impl<C> WalletEffectSimulatorV1<C> {
    /// 从生产 spine、固定 seed、受控时钟和一次性故障计划建立仿真驱动。
    pub fn new(
        spine: WalletEffectSpineV1<C>,
        seed: Seed,
        clock: ControlledClock,
        fault_plan: WalletEffectFaultPlanV1,
    ) -> Result<Self, SimError> {
        let oracle = WalletEffectOracleV1::new(&spine);
        oracle.verify_spine(&spine)?;
        let state_hash = wallet_state_hash(&spine, &oracle, None);
        let trajectory_hash = TrajectoryHash::genesis(seed, state_hash);
        Ok(Self {
            seed,
            clock,
            spine,
            oracle,
            faults: fault_plan.into_injector(),
            state_hash,
            trajectory_hash,
            last_step: 0,
            crash: None,
        })
    }

    /// 返回固定种子。
    #[must_use]
    pub const fn seed(&self) -> Seed {
        self.seed
    }

    /// 返回当前受控逻辑时钟。
    #[must_use]
    pub const fn clock(&self) -> ControlledClock {
        self.clock
    }

    /// 返回当前受控逻辑 tick。
    #[must_use]
    pub const fn clock_now(&self) -> u64 {
        self.clock.now()
    }

    /// 返回作为唯一业务状态机的生产 spine 只读引用。
    #[must_use]
    pub const fn spine(&self) -> &WalletEffectSpineV1<C> {
        &self.spine
    }

    /// 返回当前生产钱包副作用状态。
    #[must_use]
    pub const fn state(&self) -> WalletEffectStateV1 {
        self.spine.state()
    }

    /// 返回独立事实 oracle 的只读引用。
    #[must_use]
    pub const fn oracle(&self) -> &WalletEffectOracleV1 {
        &self.oracle
    }

    /// 返回当前完整仿真状态摘要。
    #[must_use]
    pub const fn state_hash(&self) -> HashDigest {
        self.state_hash
    }

    /// 返回当前累积确定性轨迹摘要。
    #[must_use]
    pub const fn trajectory_hash(&self) -> TrajectoryHash {
        self.trajectory_hash
    }

    /// 返回最后成功登记的命令步号。
    #[must_use]
    pub const fn current_step(&self) -> u64 {
        self.last_step
    }

    /// 判断当前是否处于必须显式恢复的崩溃边界。
    #[must_use]
    pub const fn is_crashed(&self) -> bool {
        self.crash.is_some()
    }

    /// 返回当前待恢复的崩溃记录。
    #[must_use]
    pub const fn crash_record(&self) -> Option<WalletEffectCrashRecordV1> {
        self.crash
    }

    /// 返回故障计划中尚未触发的指令数量。
    #[must_use]
    pub fn faults_remaining(&self) -> usize {
        self.faults.remaining()
    }

    /// 按显式增量推进受控逻辑时钟；崩溃期间拒绝继续推进。
    pub fn advance_clock(&mut self, ticks: u64) -> Result<u64, SimError> {
        if self.crash.is_some() {
            return Err(SimError::SimulatorCrashed);
        }
        self.clock.advance(ticks)
    }

    /// 推进到指定绝对逻辑 tick；禁止时钟回退，崩溃期间拒绝继续推进。
    pub fn advance_clock_to(&mut self, target: u64) -> Result<u64, SimError> {
        if self.crash.is_some() {
            return Err(SimError::SimulatorCrashed);
        }
        self.clock.advance_to(target)
    }

    /// 执行一条确定性命令并提交状态/轨迹摘要。
    pub fn execute(
        &mut self,
        command: WalletEffectSimulationCommandV1,
    ) -> Result<WalletEffectStepReceiptV1, SimError> {
        let recovering = matches!(command, WalletEffectSimulationCommandV1::RecoverFromCrash);
        if self.crash.is_some() && !recovering {
            return Err(SimError::SimulatorCrashed);
        }
        if recovering && self.crash.is_none() {
            return Err(SimError::NotCrashed);
        }

        let step = self
            .last_step
            .checked_add(1)
            .ok_or(SimError::StepOverflow)?;
        let clock_now = self.clock.now();
        let previous_state_hash = self.state_hash;
        let before = snapshot_spine(&self.spine);
        let before_state = before.state;
        let command_hash = hash_command(&command.encode());
        let mut callbacks = Vec::new();
        let mut compensation_id = None;
        let mut compensation_token = None;
        let mut crash = None;
        let mut recovered_crash = None;
        let outcome;

        if recovering {
            let record = self.crash.ok_or(SimError::NotCrashed)?;
            recovered_crash = Some(record);
            let unknown_recorded = match self.spine.state() {
                WalletEffectStateV1::Requested | WalletEffectStateV1::CompensationRequested => {
                    let disposition = self.spine.mark_result_unknown().map_err(|error| {
                        OracleViolation::new(
                            "wallet_effect_recovery_rejected",
                            format!(
                                "production spine rejected recovery unknown marker: {:?}",
                                error.code()
                            ),
                        )
                    })?;
                    let after = snapshot_spine(&self.spine);
                    self.oracle
                        .record_unknown_marker_result(before, after, disposition)?;
                    disposition == WalletEffectCallbackDispositionV1::Applied
                }
                _ => false,
            };
            outcome = WalletEffectStepOutcomeV1::Recovered { unknown_recorded };
        } else if let Some(point) = command.before_crash_point() {
            if self.faults.check_crash(step, point) {
                crash = Some(WalletEffectCrashRecordV1 {
                    step,
                    clock_now,
                    point,
                });
                outcome = WalletEffectStepOutcomeV1::NotApplied;
            } else {
                let applied = self.apply_command(&command, step, clock_now, before)?;
                outcome = applied.outcome;
                callbacks = applied.callbacks;
                compensation_id = applied.compensation_id;
                compensation_token = applied.compensation_token;
                if let Some(point) = command.after_crash_point() {
                    if self.faults.check_crash(step, point) {
                        crash = Some(WalletEffectCrashRecordV1 {
                            step,
                            clock_now,
                            point,
                        });
                    }
                }
            }
        } else {
            return Err(SimError::InvalidConfiguration(
                "wallet effect command lacks a fault checkpoint",
            ));
        }

        self.crash = crash;
        self.oracle.verify_spine(&self.spine)?;
        let state_hash = wallet_state_hash(&self.spine, &self.oracle, self.crash);
        let trajectory_hash =
            self.trajectory_hash
                .advance(step, clock_now, command_hash, state_hash);
        self.state_hash = state_hash;
        self.trajectory_hash = trajectory_hash;
        self.last_step = step;
        let after_state = self.spine.state();

        Ok(WalletEffectStepReceiptV1 {
            step,
            clock_now,
            command,
            before_state,
            after_state,
            outcome,
            callbacks,
            compensation_id,
            compensation_token,
            crash,
            recovered_crash,
            previous_state_hash,
            state_hash,
            trajectory_hash,
        })
    }

    fn apply_command(
        &mut self,
        command: &WalletEffectSimulationCommandV1,
        step: u64,
        clock_now: u64,
        before: WalletEffectSpineSnapshotV1,
    ) -> Result<WalletEffectAppliedStepV1, SimError> {
        match command {
            WalletEffectSimulationCommandV1::RequestHostEffect => {
                let result = self.spine.begin_host_effect_once();
                let after = snapshot_spine(&self.spine);
                let (accepted, outcome) = match result {
                    Ok(_) => (true, WalletEffectStepOutcomeV1::HostEffectRequested),
                    Err(error) => (
                        false,
                        WalletEffectStepOutcomeV1::HostEffectRejected(error.code()),
                    ),
                };
                self.oracle
                    .record_host_effect_result(before, after, accepted)?;
                self.oracle.verify_spine(&self.spine)?;
                Ok(WalletEffectAppliedStepV1::new(outcome))
            }
            WalletEffectSimulationCommandV1::DeliverCallbacks { outcomes } => {
                let callbacks = self.deliver_callbacks(outcomes, step, clock_now)?;
                Ok(WalletEffectAppliedStepV1 {
                    outcome: WalletEffectStepOutcomeV1::CallbacksDelivered,
                    callbacks,
                    compensation_id: None,
                    compensation_token: None,
                })
            }
            WalletEffectSimulationCommandV1::CommitCapacity(mode) => {
                self.commit_capacity(before, *mode)
            }
            WalletEffectSimulationCommandV1::RequestCompensation => {
                let result = self.spine.begin_compensation_once();
                let after = snapshot_spine(&self.spine);
                match result {
                    Ok(dispatch) => {
                        let compensation_id = dispatch.compensation_id().to_owned();
                        let compensation_token = dispatch.compensation_token().to_owned();
                        self.oracle
                            .record_compensation_result(before, after, true)?;
                        self.oracle.verify_spine(&self.spine)?;
                        Ok(WalletEffectAppliedStepV1 {
                            outcome: WalletEffectStepOutcomeV1::CompensationRequested,
                            callbacks: Vec::new(),
                            compensation_id: Some(compensation_id),
                            compensation_token: Some(compensation_token),
                        })
                    }
                    Err(error) => {
                        self.oracle
                            .record_compensation_result(before, after, false)?;
                        self.oracle.verify_spine(&self.spine)?;
                        Ok(WalletEffectAppliedStepV1::new(
                            WalletEffectStepOutcomeV1::CompensationRejected(error.code()),
                        ))
                    }
                }
            }
            WalletEffectSimulationCommandV1::MarkResultUnknown => {
                let result = self.spine.mark_result_unknown();
                let after = snapshot_spine(&self.spine);
                let outcome = match result {
                    Ok(disposition) => {
                        self.oracle
                            .record_unknown_marker_result(before, after, disposition)?;
                        WalletEffectStepOutcomeV1::UnknownMarked(disposition)
                    }
                    Err(error) => {
                        self.oracle
                            .record_unknown_rejection(before, after, error.code())?;
                        WalletEffectStepOutcomeV1::UnknownRejected(error.code())
                    }
                };
                self.oracle.verify_spine(&self.spine)?;
                Ok(WalletEffectAppliedStepV1::new(outcome))
            }
            WalletEffectSimulationCommandV1::RecoverFromCrash => Err(
                SimError::InvalidConfiguration("recovery handled outside command apply"),
            ),
        }
    }

    fn deliver_callbacks(
        &mut self,
        outcomes: &[WalletEffectCallbackOutcomeV1],
        step: u64,
        clock_now: u64,
    ) -> Result<Vec<WalletEffectCallbackReceiptV1>, SimError> {
        if outcomes.is_empty() {
            return Err(SimError::InvalidConfiguration(
                "callback batch must be nonempty",
            ));
        }
        let callbacks: Vec<WalletEffectCallbackV1> = outcomes
            .iter()
            .map(|outcome| self.spine.effect().callback(*outcome))
            .collect();
        let mut dispatcher = CallbackDispatcher::new(callbacks.len())?;
        for (index, callback) in callbacks.into_iter().enumerate() {
            let index_u64 = u64::try_from(index)
                .map_err(|_| SimError::ArithmeticOverflow("wallet callback id"))?;
            let callback_id = index_u64
                .checked_add(1)
                .ok_or(SimError::SequenceExhausted("wallet callback"))?;
            dispatcher.schedule(clock_now, callback_id, callback)?;
        }
        let delivered =
            dispatcher.deliver_due(clock_now, &mut self.faults.callback_faults, step)?;
        let mut receipts = Vec::with_capacity(delivered.len());
        for item in delivered {
            let DeliveredCallback {
                callback_id,
                ordinal,
                payload,
                duplicate,
                reordered,
            } = item;
            let outcome = payload.outcome();
            let before = snapshot_spine(&self.spine);
            let production_result = self.spine.observe_callback(&payload);
            let after = snapshot_spine(&self.spine);
            let result = match production_result {
                Ok(WalletEffectCallbackDispositionV1::Applied) => {
                    WalletEffectCallbackResultV1::Applied
                }
                Ok(WalletEffectCallbackDispositionV1::DuplicateIgnored) => {
                    WalletEffectCallbackResultV1::DuplicateIgnored
                }
                Err(error) => WalletEffectCallbackResultV1::Rejected(error.code()),
            };
            self.oracle
                .record_callback_result(before, after, outcome, result, duplicate, reordered)?;
            self.oracle.verify_spine(&self.spine)?;
            receipts.push(WalletEffectCallbackReceiptV1 {
                callback_id,
                ordinal,
                outcome,
                result,
                duplicate_delivery: duplicate,
                reordered_delivery: reordered,
            });
        }
        Ok(receipts)
    }

    fn commit_capacity(
        &mut self,
        before: WalletEffectSpineSnapshotV1,
        mode: WalletEffectCommitModeV1,
    ) -> Result<WalletEffectAppliedStepV1, SimError> {
        let result = match mode {
            WalletEffectCommitModeV1::Success => self
                .spine
                .commit_confirmed_capacity(|_, candidate| Ok::<C, &'static str>(candidate)),
            WalletEffectCommitModeV1::Failure => self.spine.commit_confirmed_capacity(|_, _| {
                Err::<C, &'static str>("simulated-wallet-capacity-commit-failure")
            }),
            WalletEffectCommitModeV1::Panic => self
                .spine
                .commit_confirmed_capacity(|_, _| simulate_capacity_commit_panic::<C>()),
        };
        let after = snapshot_spine(&self.spine);
        let (observation, outcome) = match result {
            Ok(_) => (
                WalletEffectCommitObservationV1::Committed,
                WalletEffectStepOutcomeV1::CapacityCommitted,
            ),
            Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error)) => (
                WalletEffectCommitObservationV1::Rejected(error.code()),
                WalletEffectStepOutcomeV1::CapacityCommitRejected(error.code()),
            ),
            Err(WalletEffectCommitErrorV1::CapacityCommitFailed(_)) => (
                WalletEffectCommitObservationV1::Failed,
                WalletEffectStepOutcomeV1::CapacityCommitFailed,
            ),
            Err(WalletEffectCommitErrorV1::CapacityCommitPanicked) => (
                WalletEffectCommitObservationV1::Panicked,
                WalletEffectStepOutcomeV1::CapacityCommitPanicked,
            ),
        };
        self.oracle
            .record_commit_result(before, after, observation)?;
        self.oracle.verify_spine(&self.spine)?;
        Ok(WalletEffectAppliedStepV1::new(outcome))
    }
}

struct WalletEffectAppliedStepV1 {
    outcome: WalletEffectStepOutcomeV1,
    callbacks: Vec<WalletEffectCallbackReceiptV1>,
    compensation_id: Option<String>,
    compensation_token: Option<String>,
}

impl WalletEffectAppliedStepV1 {
    fn new(outcome: WalletEffectStepOutcomeV1) -> Self {
        Self {
            outcome,
            callbacks: Vec::new(),
            compensation_id: None,
            compensation_token: None,
        }
    }
}

#[allow(clippy::panic)]
fn simulate_capacity_commit_panic<T>() -> Result<T, &'static str> {
    panic!("simulated wallet capacity commit panic")
}

fn wallet_state_hash<C>(
    spine: &WalletEffectSpineV1<C>,
    oracle: &WalletEffectOracleV1,
    crash: Option<WalletEffectCrashRecordV1>,
) -> HashDigest {
    let mut encoded = Vec::new();
    encoded.push(WALLET_STATE_ENCODING_VERSION);
    let effect = spine.effect();
    write_text(&mut encoded, effect.operation_id());
    write_text(&mut encoded, effect.attempt_id());
    write_text(&mut encoded, effect.idempotency_token());
    write_text(&mut encoded, effect.request_fingerprint());
    write_text(&mut encoded, spine.state().persisted_name());
    encoded.push(u8::from(spine.frozen_candidate().is_some()));
    encoded.push(u8::from(spine.capacity_commit_attempted()));
    encoded.push(u8::from(spine.capacity_committed()));
    encoded.push(u8::from(spine.compensation_requested()));
    encoded.push(u8::from(spine.compensation_evidence_seen()));
    write_u32(&mut encoded, oracle.external_wallet_effect_count);
    write_u32(&mut encoded, oracle.external_compensation_count);
    write_u32(&mut encoded, oracle.capacity_commit_attempt_count);
    write_u32(&mut encoded, oracle.capacity_commit_success_count);
    write_u32(&mut encoded, oracle.confirmed_callback_count);
    write_u32(&mut encoded, oracle.failed_callback_count);
    write_u32(&mut encoded, oracle.unknown_result_count);
    write_u32(&mut encoded, oracle.compensated_callback_count);
    write_u32(&mut encoded, oracle.contradictory_callback_count);
    write_u32(&mut encoded, oracle.recovery_entry_count);
    write_u32(&mut encoded, oracle.duplicate_callback_count);
    write_u32(&mut encoded, oracle.duplicate_delivery_count);
    write_u32(&mut encoded, oracle.reordered_delivery_count);
    write_u32(&mut encoded, oracle.callback_compensation_evidence_count);
    match crash {
        Some(record) => {
            encoded.push(1);
            encoded.extend_from_slice(&record.step.to_be_bytes());
            encoded.extend_from_slice(&record.clock_now.to_be_bytes());
            write_text(&mut encoded, record.point.persisted_name());
        }
        None => encoded.push(0),
    }
    hash_state(&encoded)
}

fn write_text(output: &mut Vec<u8>, value: &str) {
    let length = u64::try_from(value.len()).unwrap_or(u64::MAX);
    output.extend_from_slice(&length.to_be_bytes());
    output.extend_from_slice(value.as_bytes());
}

fn write_u32(output: &mut Vec<u8>, value: u32) {
    output.extend_from_slice(&value.to_be_bytes());
}

/// 从固定 seed 生成钱包副作用仿真命令的无内部游标生成器。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletEffectCommandGeneratorV1 {
    seed: Seed,
    noise: StableNoise,
}

impl WalletEffectCommandGeneratorV1 {
    /// 从固定种子建立命令生成器。
    #[must_use]
    pub fn new(seed: Seed) -> Self {
        Self {
            seed,
            noise: StableNoise::new(seed, WALLET_EFFECT_COMMAND_STREAM),
        }
    }

    /// 返回固定种子。
    #[must_use]
    pub const fn seed(&self) -> Seed {
        self.seed
    }

    /// 生成从零开始、指定长度的确定性命令序列。
    pub fn generate(&self, count: usize) -> Result<Vec<WalletEffectSimulationCommandV1>, SimError> {
        let mut commands = Vec::with_capacity(count);
        for index in 0..count {
            let sequence = u64::try_from(index)
                .map_err(|_| SimError::ArithmeticOverflow("wallet simulation sequence"))?;
            commands.push(self.command_at(sequence)?);
        }
        Ok(commands)
    }

    /// 按稳定索引生成单条命令，结果不依赖此前调用历史。
    pub fn command_at(&self, index: u64) -> Result<WalletEffectSimulationCommandV1, SimError> {
        let state = self.noise.sample(0, index);
        let mut rng = SplitMix64::from_state(state);
        let kind = rng.next_bounded(GENERATED_COMMAND_KIND_COUNT)?;
        let command = match kind {
            0 => WalletEffectSimulationCommandV1::RequestHostEffect,
            1 => WalletEffectSimulationCommandV1::DeliverCallbacks {
                outcomes: vec![WalletEffectCallbackOutcomeV1::Confirmed],
            },
            2 => WalletEffectSimulationCommandV1::DeliverCallbacks {
                outcomes: vec![WalletEffectCallbackOutcomeV1::Failed],
            },
            3 => WalletEffectSimulationCommandV1::DeliverCallbacks {
                outcomes: vec![WalletEffectCallbackOutcomeV1::Unknown],
            },
            4 => WalletEffectSimulationCommandV1::DeliverCallbacks {
                outcomes: vec![WalletEffectCallbackOutcomeV1::Compensated],
            },
            GENERATED_PAIR_START..=GENERATED_PAIR_END => {
                let first = generated_callback_outcome(&mut rng)?;
                let second = generated_callback_outcome(&mut rng)?;
                WalletEffectSimulationCommandV1::DeliverCallbacks {
                    outcomes: vec![first, second],
                }
            }
            GENERATED_COMMIT_SUCCESS => {
                WalletEffectSimulationCommandV1::CommitCapacity(WalletEffectCommitModeV1::Success)
            }
            GENERATED_COMMIT_FAILURE => {
                WalletEffectSimulationCommandV1::CommitCapacity(WalletEffectCommitModeV1::Failure)
            }
            GENERATED_COMPENSATION_REQUEST => WalletEffectSimulationCommandV1::RequestCompensation,
            GENERATED_UNKNOWN_RESULT => WalletEffectSimulationCommandV1::MarkResultUnknown,
            _ => {
                return Err(SimError::InvalidBound(kind));
            }
        };
        Ok(command)
    }
}

fn generated_callback_outcome(
    rng: &mut SplitMix64,
) -> Result<WalletEffectCallbackOutcomeV1, SimError> {
    let outcome = rng.next_bounded(GENERATED_CALLBACK_OUTCOME_COUNT)?;
    match outcome {
        0 => Ok(WalletEffectCallbackOutcomeV1::Confirmed),
        1 => Ok(WalletEffectCallbackOutcomeV1::Failed),
        2 => Ok(WalletEffectCallbackOutcomeV1::Unknown),
        3 => Ok(WalletEffectCallbackOutcomeV1::Compensated),
        _ => Err(SimError::InvalidBound(outcome)),
    }
}
