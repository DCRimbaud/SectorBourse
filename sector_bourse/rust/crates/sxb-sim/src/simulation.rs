//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/simulation.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   驱动确定性状态机提交、故障检查点、追加式 WAL 持久化、轨迹 hash 累积、崩溃后的日志重放
//!   恢复，以及供真实临时磁盘双槽存储使用的完整检查点编解码。
//!
//! 边界与不变量：
//!   每步先在候选状态上执行转换和独立 oracle 校验，再写入持久日志；提交前故障保持旧状态，
//!   持久化后故障从快照和日志重放得到完整新状态。日志不设置人工容量上限，也不静默丢弃记录；
//!   `checkpoint` 通过完整快照压缩已确认历史，未检查点的记录全部保留。
//!
//! 已知风险：
//!   状态机必须提供稳定规范的 `encode_state` 和严格可逆的 `decode_state`；编码不唯一会使
//!   hash 或日志校验失真。
//!
//! 失败语义：
//!   转换、oracle 或校验失败不改变已提交状态；故障检查点进入崩溃态并要求显式恢复；
//!   快照或日志损坏时 fail closed，不产生部分状态。
//!
//! 线程与生命周期：
//!   无后台线程或全局可变状态；单个 `Simulator` 由调用方串行持有，崩溃后必须恢复才能继续提交。
//!
//! 真实磁盘与宿主边界：
//!   `encode_checkpoint`/`restore_checkpoint` 由 `HostEffectDiskStoreV1` 在真实系统临时目录中
//!   原子发布和重开验证；该证据仍不等于游戏宿主、Campaign 存档或 B12 实机验收。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::clock::ControlledClock;
use crate::command::{GeneratedCommand, GeneratedCommandKind};
use crate::error::{MachineError, SimError};
use crate::fault::{FaultInjector, FaultPlan, FaultPoint};
use crate::hash::{digest_parts, hash_command, hash_state, HashDigest, TrajectoryHash};
use crate::journal::{parse_journal_record, prepare_journal_record, DurableStore, SnapshotRecord};
use crate::oracle::{IndependentOracle, OracleContext, OracleViolation};
use crate::rng::Seed;

const GENERATED_COMMAND_VERSION: u8 = 1;
const SIMULATOR_CHECKPOINT_VERSION: u8 = 1;
const SIMULATOR_CHECKPOINT_HASH_DOMAIN: &[u8] = b"SXB_SIM_SIMULATOR_CHECKPOINT_V1";

/// 可由仿真日志稳定编码、严格解码的命令契约。
pub trait DeterministicCommand: Clone + Sized {
    /// 把命令写入唯一规范字节表示。
    fn encode(&self, output: &mut Vec<u8>);

    /// 从完整规范字节恢复命令；截断、未知版本或尾随字节必须拒绝。
    fn decode(bytes: &[u8]) -> Result<Self, MachineError>;
}

/// 不读取外部世界的确定性状态机契约。
pub trait DeterministicMachine: Sized {
    /// 本状态机接受的确定性命令。
    type Command: DeterministicCommand;

    /// 在不可变前态上计算候选后态；失败时不得产生任何外部副作用。
    fn transition(&self, command: &Self::Command) -> Result<Self, MachineError>;

    /// 把完整状态写入唯一规范字节表示。
    fn encode_state(&self, output: &mut Vec<u8>);

    /// 从快照规范字节恢复状态；截断、尾随字节或非法状态必须拒绝。
    fn decode_state(bytes: &[u8]) -> Result<Self, MachineError>;

    /// 直接返回完整状态的规范摘要；默认按 `encode_state` 的规范字节计算。
    ///
    /// 领域状态机已经从领域 owner 获得覆盖完整状态的规范摘要时，可覆盖此方法，
    /// 避免每步重复序列化整份历史；摘要必须与该状态的全部可观察字段一一绑定。
    fn canonical_state_hash(&self) -> Result<Option<HashDigest>, MachineError> {
        Ok(None)
    }

    /// 核对已解码状态与快照记录的字节及摘要一致。
    fn validate_encoded_state(
        &self,
        encoded: &[u8],
        expected_hash: HashDigest,
    ) -> Result<(), MachineError> {
        let round_trip = encode_machine_state(self);
        if round_trip != encoded {
            return Err(MachineError::new(
                "non_canonical_state_encoding",
                "state decode and re-encode produced different bytes",
            ));
        }
        let actual_hash = machine_state_hash(self, encoded)?;
        if actual_hash != expected_hash {
            return Err(MachineError::new(
                "state_hash_mismatch",
                "decoded state hash does not match recorded state hash",
            ));
        }
        Ok(())
    }
}

impl DeterministicCommand for GeneratedCommand {
    fn encode(&self, output: &mut Vec<u8>) {
        output.push(GENERATED_COMMAND_VERSION);
        output.extend_from_slice(&self.sequence.to_be_bytes());
        output.push(generated_kind_to_byte(self.kind));
        output.extend_from_slice(&self.instrument.to_be_bytes());
        output.extend_from_slice(&self.quantity.to_be_bytes());
        output.extend_from_slice(&self.price.to_be_bytes());
        output.extend_from_slice(&self.client_id.to_be_bytes());
    }

    fn decode(bytes: &[u8]) -> Result<Self, MachineError> {
        const LENGTH: usize = 1 + 8 + 1 + 4 + 8 + 8 + 8;
        if bytes.len() != LENGTH {
            return Err(MachineError::new(
                "invalid_generated_command_length",
                "generated command must use the exact canonical length",
            ));
        }
        let version = bytes
            .first()
            .copied()
            .ok_or_else(|| MachineError::new("invalid_generated_command", "missing version"))?;
        if version != GENERATED_COMMAND_VERSION {
            return Err(MachineError::new(
                "invalid_generated_command_version",
                "unsupported generated command version",
            ));
        }
        let sequence = read_fixed_u64(bytes, 1, 9)?;
        let kind_byte = bytes
            .get(9)
            .copied()
            .ok_or_else(|| MachineError::new("invalid_generated_command", "missing kind"))?;
        let kind = generated_kind_from_byte(kind_byte)?;
        let instrument = read_fixed_u32(bytes, 10, 14)?;
        let quantity = read_fixed_i64(bytes, 14, 22)?;
        let price = read_fixed_i64(bytes, 22, 30)?;
        let client_id = read_fixed_u64(bytes, 30, 38)?;
        Ok(Self {
            sequence,
            kind,
            instrument,
            quantity,
            price,
            client_id,
        })
    }
}

fn generated_kind_to_byte(kind: GeneratedCommandKind) -> u8 {
    match kind {
        GeneratedCommandKind::SubmitOrder => 0,
        GeneratedCommandKind::CancelOrder => 1,
        GeneratedCommandKind::Deposit => 2,
        GeneratedCommandKind::Withdraw => 3,
        GeneratedCommandKind::AdvanceClock => 4,
        GeneratedCommandKind::Save => 5,
        GeneratedCommandKind::Reload => 6,
        GeneratedCommandKind::Callback => 7,
    }
}

fn generated_kind_from_byte(value: u8) -> Result<GeneratedCommandKind, MachineError> {
    match value {
        0 => Ok(GeneratedCommandKind::SubmitOrder),
        1 => Ok(GeneratedCommandKind::CancelOrder),
        2 => Ok(GeneratedCommandKind::Deposit),
        3 => Ok(GeneratedCommandKind::Withdraw),
        4 => Ok(GeneratedCommandKind::AdvanceClock),
        5 => Ok(GeneratedCommandKind::Save),
        6 => Ok(GeneratedCommandKind::Reload),
        7 => Ok(GeneratedCommandKind::Callback),
        _ => Err(MachineError::new(
            "invalid_generated_command_kind",
            "unknown generated command kind",
        )),
    }
}

fn read_fixed_u32(bytes: &[u8], start: usize, end: usize) -> Result<u32, MachineError> {
    let value = bytes
        .get(start..end)
        .ok_or_else(|| MachineError::new("invalid_generated_command", "missing u32 field"))?;
    let array: [u8; 4] = value
        .try_into()
        .map_err(|_| MachineError::new("invalid_generated_command", "invalid u32 field"))?;
    Ok(u32::from_be_bytes(array))
}

fn read_fixed_u64(bytes: &[u8], start: usize, end: usize) -> Result<u64, MachineError> {
    let value = bytes
        .get(start..end)
        .ok_or_else(|| MachineError::new("invalid_generated_command", "missing u64 field"))?;
    let array: [u8; 8] = value
        .try_into()
        .map_err(|_| MachineError::new("invalid_generated_command", "invalid u64 field"))?;
    Ok(u64::from_be_bytes(array))
}

fn read_fixed_i64(bytes: &[u8], start: usize, end: usize) -> Result<i64, MachineError> {
    let value = read_fixed_u64(bytes, start, end)?;
    Ok(i64::from_be_bytes(value.to_be_bytes()))
}

/// 崩溃注入的步号和检查点记录。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CrashRecord {
    /// 崩溃所属的仿真步。
    pub step: u64,
    /// 命中的故障检查点。
    pub point: FaultPoint,
}

/// 单步成功提交的确定性回执。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StepReceipt {
    /// 本步序号。
    pub step: u64,
    /// 本步使用的受控逻辑 tick。
    pub clock_now: u64,
    /// 提交前状态 hash。
    pub previous_state_hash: HashDigest,
    /// 提交后状态 hash。
    pub state_hash: HashDigest,
    /// 累积轨迹 hash。
    pub trajectory_hash: TrajectoryHash,
    /// 已持久化日志记录的 hash。
    pub journal_entry_hash: HashDigest,
}

/// 从持久化快照与日志恢复后的结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RecoveryReport {
    /// 触发恢复的崩溃检查点。
    pub crash: CrashRecord,
    /// 恢复后的最后提交步。
    pub recovered_step: u64,
    /// 恢复后的逻辑 tick。
    pub recovered_clock_now: u64,
    /// 恢复后的状态 hash。
    pub recovered_state_hash: HashDigest,
    /// 恢复后的累积轨迹 hash。
    pub recovered_trajectory_hash: TrajectoryHash,
    /// 本次从日志实际重放的记录数。
    pub replayed_entries: usize,
}

/// 绑定状态机、受控时钟和追加式持久化日志的确定性仿真器。
#[derive(Clone, Debug)]
pub struct Simulator<M: DeterministicMachine> {
    seed: Seed,
    clock: ControlledClock,
    machine: M,
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
    last_step: u64,
    store: DurableStore,
    faults: FaultInjector,
    crash: Option<CrashRecord>,
}

impl<M: DeterministicMachine> Simulator<M> {
    /// 从固定 seed、初始状态、受控时钟和故障计划建立仿真器。
    pub fn new(
        seed: Seed,
        clock: ControlledClock,
        initial_state: M,
        fault_plan: FaultPlan,
    ) -> Result<Self, SimError> {
        let state_bytes = encode_canonical_state(&initial_state)?;
        let state_hash = machine_state_hash(&initial_state, &state_bytes)?;
        let trajectory_hash = TrajectoryHash::genesis(seed, state_hash);
        let snapshot = SnapshotRecord::new(
            0,
            clock.now(),
            &state_bytes,
            state_hash,
            trajectory_hash,
            HashDigest::ZERO,
        )?;
        Ok(Self {
            seed,
            clock,
            machine: initial_state,
            state_hash,
            trajectory_hash,
            last_step: 0,
            store: DurableStore::new(snapshot),
            faults: fault_plan.into_injector(),
            crash: None,
        })
    }

    /// 返回固定种子。
    #[must_use]
    pub const fn seed(&self) -> Seed {
        self.seed
    }

    /// 返回当前逻辑时钟。
    #[must_use]
    pub const fn clock(&self) -> ControlledClock {
        self.clock
    }

    /// 返回当前逻辑 tick。
    #[must_use]
    pub const fn clock_now(&self) -> u64 {
        self.clock.now()
    }

    /// 返回当前易失状态引用。
    #[must_use]
    pub const fn state(&self) -> &M {
        &self.machine
    }

    /// 返回当前状态 hash。
    #[must_use]
    pub const fn state_hash(&self) -> HashDigest {
        self.state_hash
    }

    /// 返回当前累积轨迹 hash。
    #[must_use]
    pub const fn trajectory_hash(&self) -> TrajectoryHash {
        self.trajectory_hash
    }

    /// 返回最后成功提交的仿真步；初始状态为零。
    #[must_use]
    pub const fn current_step(&self) -> u64 {
        self.last_step
    }

    /// 返回当前是否处于崩溃待恢复状态。
    #[must_use]
    pub const fn is_crashed(&self) -> bool {
        self.crash.is_some()
    }

    /// 返回当前待恢复的崩溃记录。
    #[must_use]
    pub const fn crash_record(&self) -> Option<CrashRecord> {
        self.crash
    }

    /// 返回故障注入器引用。
    #[must_use]
    pub const fn fault_injector(&self) -> &FaultInjector {
        &self.faults
    }

    /// 返回故障注入器可变引用，供回调调度器消费同一步的回调故障。
    pub fn fault_injector_mut(&mut self) -> &mut FaultInjector {
        &mut self.faults
    }

    /// 返回当前快照步号。
    #[must_use]
    pub fn snapshot_step(&self) -> u64 {
        self.store.snapshot().step()
    }

    /// 返回当前日志记录数。
    #[must_use]
    pub fn journal_len(&self) -> usize {
        self.store.journal_len()
    }

    /// 返回当前日志编码字节数。
    #[must_use]
    pub fn journal_bytes(&self) -> usize {
        self.store.journal_bytes()
    }

    /// 推进易失逻辑时钟；崩溃恢复会回退到最近持久化或日志中记录的 tick。
    pub fn advance_clock(&mut self, ticks: u64) -> Result<u64, SimError> {
        if self.crash.is_some() {
            return Err(SimError::SimulatorCrashed);
        }
        self.clock.advance(ticks)
    }

    /// 提交一条命令，不附加独立 oracle 校验。
    pub fn execute(&mut self, command: M::Command) -> Result<StepReceipt, SimError> {
        self.execute_inner(command, |_, _, _, _, _| Ok(()))
    }

    /// 在候选提交前执行独立 oracle，再提交一条命令。
    pub fn execute_checked<O>(
        &mut self,
        command: M::Command,
        oracle: &O,
    ) -> Result<StepReceipt, SimError>
    where
        O: IndependentOracle<M, M::Command>,
    {
        self.execute_inner(
            command,
            |before_context, after_context, before, command, after| {
                oracle.verify_invariants(before_context, before)?;
                oracle.verify_transition(after_context, before, command, after)?;
                oracle.verify_invariants(after_context, after)
            },
        )
    }

    /// 把当前完整状态写入新快照并压缩已确认日志。
    pub fn checkpoint(&mut self) -> Result<(), SimError> {
        if self.crash.is_some() {
            return Err(SimError::SimulatorCrashed);
        }
        let state_bytes = encode_machine_state(&self.machine);
        let snapshot = SnapshotRecord::new(
            self.last_step,
            self.clock.now(),
            &state_bytes,
            self.state_hash,
            self.trajectory_hash,
            self.store.log_head(),
        )?;
        self.store.write_snapshot(snapshot);
        Ok(())
    }

    /// 从持久化快照和日志重放恢复崩溃前的完整旧状态或新状态。
    pub fn recover(&mut self) -> Result<RecoveryReport, SimError> {
        let crash = self.crash.ok_or(SimError::NotCrashed)?;
        let replay = replay_durable::<M>(&self.store, self.seed)?;
        self.clock = ControlledClock::new(replay.clock_now);
        self.machine = replay.machine;
        self.state_hash = replay.state_hash;
        self.trajectory_hash = replay.trajectory_hash;
        self.last_step = replay.last_step;
        self.crash = None;
        Ok(RecoveryReport {
            crash,
            recovered_step: replay.last_step,
            recovered_clock_now: replay.clock_now,
            recovered_state_hash: replay.state_hash,
            recovered_trajectory_hash: replay.trajectory_hash,
            replayed_entries: replay.replayed_entries,
        })
    }

    /// 导出包含状态机、固定 seed、逻辑时钟、步号、状态/轨迹摘要和日志链头的完整检查点。
    ///
    /// 该格式只压缩已确认的内存日志，不设置业务状态容量上限；解码必须验证完整长度、
    /// 状态规范重编码和内部 SHA-256。真实磁盘原子替换由外层存储负责。
    pub fn encode_checkpoint(&self) -> Result<Vec<u8>, SimError> {
        let state_bytes = encode_canonical_state(&self.machine)?;
        let state_length = u64::try_from(state_bytes.len())
            .map_err(|_| SimError::ArithmeticOverflow("checkpoint state length"))?;
        let mut body = Vec::new();
        body.push(SIMULATOR_CHECKPOINT_VERSION);
        body.extend_from_slice(&self.seed.get().to_be_bytes());
        body.extend_from_slice(&self.clock.now().to_be_bytes());
        body.extend_from_slice(&self.last_step.to_be_bytes());
        body.extend_from_slice(self.state_hash.as_bytes());
        body.extend_from_slice(self.trajectory_hash.digest().as_bytes());
        body.extend_from_slice(self.store.log_head().as_bytes());
        body.extend_from_slice(&state_length.to_be_bytes());
        body.extend_from_slice(&state_bytes);
        let checksum = digest_parts(SIMULATOR_CHECKPOINT_HASH_DOMAIN, &[&body]);
        body.extend_from_slice(checksum.as_bytes());
        Ok(body)
    }

    /// 从完整检查点重建仿真器；任何截断、尾随字节、摘要不符或状态重编码漂移都失败关闭。
    pub fn restore_checkpoint(bytes: &[u8], fault_plan: FaultPlan) -> Result<Self, SimError> {
        const FIXED_BODY_BYTES: usize = 129;
        if bytes.len() < FIXED_BODY_BYTES.saturating_add(32) {
            return Err(SimError::SnapshotCorrupt {
                reason: "simulator checkpoint is truncated".to_owned(),
            });
        }
        let checksum_offset = bytes.len().saturating_sub(32);
        let body = bytes
            .get(..checksum_offset)
            .ok_or_else(|| SimError::SnapshotCorrupt {
                reason: "simulator checkpoint body is missing".to_owned(),
            })?;
        let stored_checksum = bytes
            .get(checksum_offset..)
            .and_then(|raw| <[u8; 32]>::try_from(raw).ok())
            .map(HashDigest::from_bytes)
            .ok_or_else(|| SimError::SnapshotCorrupt {
                reason: "simulator checkpoint checksum is truncated".to_owned(),
            })?;
        if digest_parts(SIMULATOR_CHECKPOINT_HASH_DOMAIN, &[body]) != stored_checksum {
            return Err(SimError::SnapshotCorrupt {
                reason: "simulator checkpoint checksum mismatch".to_owned(),
            });
        }
        let mut reader = CheckpointReader::new(body);
        let version = reader.read_u8()?;
        if version != SIMULATOR_CHECKPOINT_VERSION {
            return Err(SimError::SnapshotCorrupt {
                reason: "unsupported simulator checkpoint version".to_owned(),
            });
        }
        let seed = Seed::new(reader.read_u64()?);
        let clock_now = reader.read_u64()?;
        let last_step = reader.read_u64()?;
        let state_hash = reader.read_hash()?;
        let trajectory_hash = TrajectoryHash::from_digest(reader.read_hash()?);
        let log_head = reader.read_hash()?;
        let state_length_u64 = reader.read_u64()?;
        let state_length = usize::try_from(state_length_u64)
            .map_err(|_| SimError::ArithmeticOverflow("checkpoint state length exceeds usize"))?;
        let state_bytes = reader.read_bytes(state_length)?.to_vec();
        if reader.remaining() != 0 {
            return Err(SimError::SnapshotCorrupt {
                reason: "simulator checkpoint has trailing bytes".to_owned(),
            });
        }
        let machine = M::decode_state(&state_bytes).map_err(SimError::Machine)?;
        let reencoded = encode_canonical_state(&machine)?;
        if reencoded != state_bytes {
            return Err(SimError::SnapshotCorrupt {
                reason: "simulator checkpoint state encoding is not canonical".to_owned(),
            });
        }
        let recomputed_hash =
            machine_state_hash(&machine, &reencoded).map_err(SimError::Machine)?;
        if recomputed_hash != state_hash {
            return Err(SimError::SnapshotCorrupt {
                reason: "simulator checkpoint state hash mismatch".to_owned(),
            });
        }
        if last_step == 0 && trajectory_hash != TrajectoryHash::genesis(seed, state_hash) {
            return Err(SimError::SnapshotCorrupt {
                reason: "simulator checkpoint genesis trajectory mismatch".to_owned(),
            });
        }
        let snapshot = SnapshotRecord::new(
            last_step,
            clock_now,
            &state_bytes,
            state_hash,
            trajectory_hash,
            log_head,
        )?;
        Ok(Self {
            seed,
            clock: ControlledClock::new(clock_now),
            machine,
            state_hash,
            trajectory_hash,
            last_step,
            store: DurableStore::new(snapshot),
            faults: fault_plan.into_injector(),
            crash: None,
        })
    }

    fn execute_inner<F>(&mut self, command: M::Command, verify: F) -> Result<StepReceipt, SimError>
    where
        F: FnOnce(
            &OracleContext,
            &OracleContext,
            &M,
            &M::Command,
            &M,
        ) -> Result<(), OracleViolation>,
    {
        if self.crash.is_some() {
            return Err(SimError::SimulatorCrashed);
        }
        let step = self
            .last_step
            .checked_add(1)
            .ok_or(SimError::StepOverflow)?;
        if self.faults.check(step, FaultPoint::BeforeCommit) {
            return Err(self.crash(step, FaultPoint::BeforeCommit));
        }

        let clock_now = self.clock.now();
        let before_context = OracleContext {
            seed: self.seed,
            step,
            clock_now,
            state_hash: self.state_hash,
            trajectory_hash: self.trajectory_hash,
        };
        let candidate = self
            .machine
            .transition(&command)
            .map_err(SimError::Machine)?;
        let next_state_hash = machine_state_hash_without_bytes(&candidate)?;
        let command_bytes = encode_command(&command);
        let command_hash = hash_command(&command_bytes);
        let next_trajectory =
            self.trajectory_hash
                .advance(step, clock_now, command_hash, next_state_hash);
        let after_context = OracleContext {
            seed: self.seed,
            step,
            clock_now,
            state_hash: next_state_hash,
            trajectory_hash: next_trajectory,
        };
        verify(
            &before_context,
            &after_context,
            &self.machine,
            &command,
            &candidate,
        )?;

        let (record, entry_hash) = prepare_journal_record(
            step,
            clock_now,
            self.store.log_head(),
            &command_bytes,
            command_hash,
            next_state_hash,
            next_trajectory,
        )?;
        self.store.validate_append(record.len())?;

        if self.faults.check(step, FaultPoint::AfterCommit) {
            return Err(self.crash(step, FaultPoint::AfterCommit));
        }
        if self.faults.check(step, FaultPoint::BeforePersistence) {
            return Err(self.crash(step, FaultPoint::BeforePersistence));
        }

        self.store.append(record, entry_hash)?;
        self.machine = candidate;
        self.state_hash = next_state_hash;
        self.trajectory_hash = next_trajectory;
        self.last_step = step;

        if self.faults.check(step, FaultPoint::AfterPersistence) {
            return Err(self.crash(step, FaultPoint::AfterPersistence));
        }

        Ok(StepReceipt {
            step,
            clock_now,
            previous_state_hash: before_context.state_hash,
            state_hash: next_state_hash,
            trajectory_hash: next_trajectory,
            journal_entry_hash: entry_hash,
        })
    }

    fn crash(&mut self, step: u64, point: FaultPoint) -> SimError {
        self.crash = Some(CrashRecord { step, point });
        SimError::FaultTriggered { step, point }
    }
}

struct CheckpointReader<'a> {
    bytes: &'a [u8],
    offset: usize,
}

impl<'a> CheckpointReader<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    const fn remaining(&self) -> usize {
        self.bytes.len().saturating_sub(self.offset)
    }

    fn read_bytes(&mut self, length: usize) -> Result<&'a [u8], SimError> {
        let end = self
            .offset
            .checked_add(length)
            .ok_or(SimError::ArithmeticOverflow("checkpoint field offset"))?;
        let value = self
            .bytes
            .get(self.offset..end)
            .ok_or_else(|| SimError::SnapshotCorrupt {
                reason: "simulator checkpoint field is truncated".to_owned(),
            })?;
        self.offset = end;
        Ok(value)
    }

    fn read_u8(&mut self) -> Result<u8, SimError> {
        self.read_bytes(1)?
            .first()
            .copied()
            .ok_or_else(|| SimError::SnapshotCorrupt {
                reason: "simulator checkpoint byte is missing".to_owned(),
            })
    }

    fn read_u64(&mut self) -> Result<u64, SimError> {
        let raw: [u8; 8] =
            self.read_bytes(8)?
                .try_into()
                .map_err(|_| SimError::SnapshotCorrupt {
                    reason: "simulator checkpoint u64 is truncated".to_owned(),
                })?;
        Ok(u64::from_be_bytes(raw))
    }

    fn read_hash(&mut self) -> Result<HashDigest, SimError> {
        let raw: [u8; 32] =
            self.read_bytes(32)?
                .try_into()
                .map_err(|_| SimError::SnapshotCorrupt {
                    reason: "simulator checkpoint hash is truncated".to_owned(),
                })?;
        Ok(HashDigest::from_bytes(raw))
    }
}

fn encode_machine_state<M: DeterministicMachine>(machine: &M) -> Vec<u8> {
    let mut output = Vec::new();
    machine.encode_state(&mut output);
    output
}

fn machine_state_hash_without_bytes<M: DeterministicMachine>(
    machine: &M,
) -> Result<HashDigest, SimError> {
    if let Some(hash) = machine.canonical_state_hash().map_err(SimError::Machine)? {
        return Ok(hash);
    }
    let encoded = encode_canonical_state(machine)?;
    Ok(hash_state(&encoded))
}

fn machine_state_hash<M: DeterministicMachine>(
    machine: &M,
    encoded: &[u8],
) -> Result<HashDigest, MachineError> {
    match machine.canonical_state_hash()? {
        Some(hash) => Ok(hash),
        None => Ok(hash_state(encoded)),
    }
}

fn encode_canonical_state<M: DeterministicMachine>(machine: &M) -> Result<Vec<u8>, SimError> {
    let bytes = encode_machine_state(machine);
    let decoded = M::decode_state(&bytes).map_err(SimError::Machine)?;
    let round_trip = encode_machine_state(&decoded);
    if round_trip != bytes {
        return Err(SimError::Machine(MachineError::new(
            "non_canonical_state_encoding",
            "state decode and re-encode produced different bytes",
        )));
    }
    Ok(bytes)
}

fn encode_command<C: DeterministicCommand>(command: &C) -> Vec<u8> {
    let mut output = Vec::new();
    command.encode(&mut output);
    output
}

struct ReplayOutcome<M: DeterministicMachine> {
    machine: M,
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
    last_step: u64,
    clock_now: u64,
    replayed_entries: usize,
}

fn replay_durable<M: DeterministicMachine>(
    store: &DurableStore,
    seed: Seed,
) -> Result<ReplayOutcome<M>, SimError> {
    let snapshot = store.decode_snapshot()?;
    if snapshot.step == 0
        && snapshot.trajectory_hash != TrajectoryHash::genesis(seed, snapshot.state_hash)
    {
        return Err(SimError::SnapshotCorrupt {
            reason: "initial trajectory hash does not match simulation seed".to_owned(),
        });
    }
    let mut machine = M::decode_state(&snapshot.state_bytes).map_err(SimError::Machine)?;
    if let Err(error) = machine.validate_encoded_state(&snapshot.state_bytes, snapshot.state_hash) {
        return Err(SimError::SnapshotCorrupt {
            reason: format!("snapshot state validation failed: {error}"),
        });
    }

    let mut state_hash = snapshot.state_hash;
    let mut trajectory_hash = snapshot.trajectory_hash;
    let mut last_step = snapshot.step;
    let mut clock_now = snapshot.clock_now;
    let mut log_head = snapshot.log_head;
    let mut replayed_entries = 0_usize;

    for record in store.journal() {
        let expected_step = last_step.checked_add(1).ok_or(SimError::StepOverflow)?;
        let entry = parse_journal_record::<M::Command>(record, expected_step)?;
        if entry.step != expected_step {
            return Err(SimError::JournalCorrupt {
                step: entry.step,
                reason: format!("expected step {expected_step}"),
            });
        }
        if entry.previous_entry_hash != log_head {
            return Err(SimError::JournalCorrupt {
                step: entry.step,
                reason: "journal chain hash mismatch".to_owned(),
            });
        }
        if entry.clock_now < clock_now {
            return Err(SimError::JournalCorrupt {
                step: entry.step,
                reason: "journal logical clock moved backwards".to_owned(),
            });
        }

        let candidate = machine
            .transition(&entry.command)
            .map_err(SimError::Machine)?;
        let candidate_hash = machine_state_hash_without_bytes(&candidate)?;
        if candidate_hash != entry.state_hash {
            return Err(SimError::JournalCorrupt {
                step: entry.step,
                reason: "replayed state hash mismatch".to_owned(),
            });
        }
        let expected_trajectory = trajectory_hash.advance(
            entry.step,
            entry.clock_now,
            entry.command_hash,
            candidate_hash,
        );
        if expected_trajectory.digest() != entry.trajectory_digest {
            return Err(SimError::JournalCorrupt {
                step: entry.step,
                reason: "replayed trajectory hash mismatch".to_owned(),
            });
        }

        machine = candidate;
        state_hash = candidate_hash;
        trajectory_hash = expected_trajectory;
        last_step = entry.step;
        clock_now = entry.clock_now;
        log_head = entry.entry_hash;
        replayed_entries = replayed_entries
            .checked_add(1)
            .ok_or(SimError::ArithmeticOverflow("replayed entry count"))?;
    }
    if log_head != store.log_head() {
        return Err(SimError::JournalCorrupt {
            step: last_step,
            reason: "journal chain head mismatch".to_owned(),
        });
    }
    Ok(ReplayOutcome {
        machine,
        state_hash,
        trajectory_hash,
        last_step,
        clock_now,
        replayed_entries,
    })
}

#[cfg(test)]
mod tests {
    use super::{
        CrashRecord, DeterministicCommand, DeterministicMachine, RecoveryReport, Simulator,
        StepReceipt,
    };
    use crate::command::{CommandGenerator, CommandGeneratorConfig, GeneratedCommand};
    use crate::error::{MachineError, SimError};
    use crate::fault::{FaultPlan, FaultPoint};
    use crate::oracle::{IndependentOracle, OracleContext, OracleViolation};
    use crate::rng::Seed;
    use crate::ControlledClock;

    #[derive(Clone, Debug, Eq, PartialEq)]
    struct BalanceState {
        total: i64,
    }

    impl DeterministicMachine for BalanceState {
        type Command = GeneratedCommand;

        fn transition(&self, command: &Self::Command) -> Result<Self, MachineError> {
            self.total
                .checked_add(command.quantity)
                .map(|total| Self { total })
                .ok_or_else(|| MachineError::new("balance_overflow", "balance overflow"))
        }

        fn encode_state(&self, output: &mut Vec<u8>) {
            output.extend_from_slice(&self.total.to_be_bytes());
        }

        fn decode_state(bytes: &[u8]) -> Result<Self, MachineError> {
            let array: [u8; 8] = bytes.try_into().map_err(|_| {
                MachineError::new("balance_decode", "balance state must be eight bytes")
            })?;
            Ok(Self {
                total: i64::from_be_bytes(array),
            })
        }
    }

    struct BalanceOracle;

    impl IndependentOracle<BalanceState, GeneratedCommand> for BalanceOracle {
        fn verify_invariants(
            &self,
            _context: &OracleContext,
            state: &BalanceState,
        ) -> Result<(), OracleViolation> {
            if state.total < 0 {
                return Err(OracleViolation::new(
                    "negative_balance",
                    "balance must not be negative",
                ));
            }
            Ok(())
        }

        fn verify_transition(
            &self,
            _context: &OracleContext,
            before: &BalanceState,
            command: &GeneratedCommand,
            after: &BalanceState,
        ) -> Result<(), OracleViolation> {
            let expected = before
                .total
                .checked_add(command.quantity)
                .ok_or_else(|| OracleViolation::new("overflow", "expected balance overflow"))?;
            if after.total != expected {
                return Err(OracleViolation::new(
                    "balance_transition_mismatch",
                    "oracle balance differs from committed candidate",
                ));
            }
            Ok(())
        }
    }

    struct RejectingOracle;

    impl IndependentOracle<BalanceState, GeneratedCommand> for RejectingOracle {
        fn verify_invariants(
            &self,
            _context: &OracleContext,
            _state: &BalanceState,
        ) -> Result<(), OracleViolation> {
            Ok(())
        }

        fn verify_transition(
            &self,
            _context: &OracleContext,
            _before: &BalanceState,
            _command: &GeneratedCommand,
            _after: &BalanceState,
        ) -> Result<(), OracleViolation> {
            Err(OracleViolation::new(
                "forced_rejection",
                "oracle rejects transition for regression test",
            ))
        }
    }

    fn commands(seed: u64, count: usize) -> Result<Vec<GeneratedCommand>, SimError> {
        let config = CommandGeneratorConfig::new(4, 25, 10, 200)?;
        CommandGenerator::new(Seed::new(seed), config).generate(count)
    }

    fn simulator(seed: u64, faults: FaultPlan) -> Result<Simulator<BalanceState>, SimError> {
        Simulator::new(
            Seed::new(seed),
            ControlledClock::new(100),
            BalanceState { total: 0 },
            faults,
        )
    }

    fn run(
        seed: u64,
        commands: &[GeneratedCommand],
    ) -> Result<(Simulator<BalanceState>, Vec<StepReceipt>), SimError> {
        let mut sim = simulator(seed, FaultPlan::new())?;
        let mut receipts = Vec::with_capacity(commands.len());
        for command in commands {
            receipts.push(sim.execute_checked(command.clone(), &BalanceOracle)?);
        }
        Ok((sim, receipts))
    }

    #[test]
    fn same_seed_matches_and_different_seed_is_distinguishable(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let first_commands = commands(77, 48)?;
        let second_commands = commands(77, 48)?;
        let other_commands = commands(78, 48)?;
        let (first_sim, first_receipts) = run(77, &first_commands)?;
        let (second_sim, second_receipts) = run(77, &second_commands)?;
        let (other_sim, other_receipts) = run(78, &other_commands)?;

        assert_eq!(first_receipts, second_receipts);
        assert_eq!(first_sim.state_hash(), second_sim.state_hash());
        assert_eq!(first_sim.trajectory_hash(), second_sim.trajectory_hash());
        assert_ne!(first_receipts, other_receipts);
        assert_ne!(first_sim.trajectory_hash(), other_sim.trajectory_hash());
        for pair in first_receipts.windows(2) {
            if let [before, after] = pair {
                assert_eq!(before.state_hash, after.previous_state_hash);
                assert_ne!(before.trajectory_hash, after.trajectory_hash);
            }
        }
        Ok(())
    }

    #[test]
    fn all_commit_and_persistence_fault_points_recover_old_or_new_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let generated = commands(101, 6)?;
        let (baseline, receipts) = run(101, &generated)?;
        let fault_points = [
            FaultPoint::BeforeCommit,
            FaultPoint::AfterCommit,
            FaultPoint::BeforePersistence,
            FaultPoint::AfterPersistence,
        ];
        for point in fault_points {
            let replay_once = || -> Result<RecoveryReport, SimError> {
                let mut plan = FaultPlan::new();
                plan.schedule(6, point)?;
                let mut sim = simulator(101, plan)?;
                for command in generated.iter().take(5) {
                    let _ = sim.execute_checked(command.clone(), &BalanceOracle)?;
                }
                assert!(matches!(
                    sim.execute_checked(
                        generated
                            .get(5)
                            .cloned()
                            .ok_or(SimError::InvalidConfiguration("missing test command"))?,
                        &BalanceOracle,
                    ),
                    Err(SimError::FaultTriggered { .. })
                ));
                assert_eq!(sim.crash_record(), Some(CrashRecord { step: 6, point }));
                assert_eq!(
                    sim.execute(
                        generated
                            .get(5)
                            .cloned()
                            .ok_or(SimError::InvalidConfiguration("missing test command"))?
                    ),
                    Err(SimError::SimulatorCrashed)
                );
                sim.recover()
            };
            let first = replay_once()?;
            let second = replay_once()?;
            assert_eq!(first, second);
            let expected_receipt = if point == FaultPoint::AfterPersistence {
                receipts.get(5)
            } else {
                receipts.get(4)
            }
            .ok_or(SimError::InvalidConfiguration("missing baseline receipt"))?;
            assert_eq!(first.recovered_step, expected_receipt.step);
            assert_eq!(first.recovered_state_hash, expected_receipt.state_hash);
            assert_eq!(
                first.recovered_trajectory_hash,
                expected_receipt.trajectory_hash
            );
            if point == FaultPoint::AfterPersistence {
                assert_eq!(first.recovered_state_hash, baseline.state_hash());
                assert_eq!(first.replayed_entries, 6);
            } else {
                assert_eq!(first.replayed_entries, 5);
            }
        }
        Ok(())
    }

    #[test]
    fn checkpoint_compacts_journal_and_preserves_all_uncheckpointed_records(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let generated = commands(202, 300)?;
        let mut plan = FaultPlan::new();
        plan.schedule(256, FaultPoint::AfterPersistence)?;
        let mut sim = simulator(202, plan)?;
        for command in generated.iter().take(128) {
            let _ = sim.execute_checked(command.clone(), &BalanceOracle)?;
        }
        assert_eq!(sim.journal_len(), 128);
        assert!(sim.journal_bytes() > 0);
        let bytes_before_checkpoint = sim.journal_bytes();
        sim.checkpoint()?;
        assert_eq!(sim.journal_len(), 0);
        assert_eq!(sim.journal_bytes(), 0);
        assert_eq!(sim.snapshot_step(), 128);
        assert!(bytes_before_checkpoint > 0);

        for command in generated.iter().skip(128).take(127) {
            let _ = sim.execute_checked(command.clone(), &BalanceOracle)?;
        }
        assert_eq!(sim.journal_len(), 127);
        let fault_command = generated
            .get(255)
            .cloned()
            .ok_or(SimError::InvalidConfiguration("missing command"))?;
        assert!(matches!(
            sim.execute_checked(fault_command, &BalanceOracle),
            Err(SimError::FaultTriggered {
                step: 256,
                point: FaultPoint::AfterPersistence
            })
        ));
        let report = sim.recover()?;
        assert_eq!(report.replayed_entries, 128);
        assert_eq!(report.recovered_step, 256);
        assert_eq!(sim.journal_len(), 128);
        assert!(sim.journal_bytes() > 0);

        sim.checkpoint()?;
        assert_eq!(sim.journal_len(), 0);
        assert_eq!(sim.snapshot_step(), 256);
        for command in generated.iter().skip(256) {
            let _ = sim.execute_checked(command.clone(), &BalanceOracle)?;
        }
        assert_eq!(sim.current_step(), 300);
        assert_eq!(sim.journal_len(), 44);
        Ok(())
    }

    #[test]
    fn oracle_rejection_is_atomic_and_tampered_log_fails_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let generated = commands(303, 2)?;
        let mut sim = simulator(303, FaultPlan::new())?;
        let initial_hash = sim.state_hash();
        let initial_trajectory = sim.trajectory_hash();
        let command = generated
            .first()
            .cloned()
            .ok_or(SimError::InvalidConfiguration("missing command"))?;
        assert!(matches!(
            sim.execute_checked(command, &RejectingOracle),
            Err(SimError::Oracle(_))
        ));
        assert_eq!(sim.state_hash(), initial_hash);
        assert_eq!(sim.trajectory_hash(), initial_trajectory);
        assert_eq!(sim.current_step(), 0);
        assert_eq!(sim.journal_len(), 0);

        let mut plan = FaultPlan::new();
        plan.schedule(1, FaultPoint::AfterPersistence)?;
        let mut broken = simulator(303, plan)?;
        let command = generated
            .first()
            .cloned()
            .ok_or(SimError::InvalidConfiguration("missing command"))?;
        assert!(matches!(
            broken.execute_checked(command.clone(), &BalanceOracle),
            Err(SimError::FaultTriggered { .. })
        ));
        assert!(broken.store.corrupt_first_journal_record_for_test());
        assert!(matches!(
            broken.recover(),
            Err(SimError::JournalCorrupt { .. })
        ));
        Ok(())
    }

    #[test]
    fn generated_command_codec_round_trips_strictly() -> Result<(), Box<dyn std::error::Error>> {
        let command = commands(404, 1)?
            .into_iter()
            .next()
            .ok_or(SimError::InvalidConfiguration("missing command"))?;
        let mut bytes = Vec::new();
        command.encode(&mut bytes);
        assert_eq!(GeneratedCommand::decode(&bytes)?, command);
        let mut trailing = bytes.clone();
        trailing.push(0);
        assert!(GeneratedCommand::decode(&trailing).is_err());
        Ok(())
    }
}
