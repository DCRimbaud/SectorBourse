//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/lib.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   提供离线确定性仿真基础设施，包括固定种子随机流、稳定噪声、逻辑时钟、确定顺序事件队列、
//!   命令序列生成、故障检查点、独立 oracle、状态与轨迹 hash、基于快照和日志的崩溃恢复，以及
//!   显式由测试临时目录驱动的双槽真实磁盘检查点存储。
//!
//! 边界与不变量：
//!   本 crate 不连接生产运行路径、游戏、JNI 或宿主时钟，也不读取系统随机源；只有调用方显式
//!   传入目录的 `HostEffectDiskStoreV1` 访问系统临时文件，不接触正式存档。事件队列、故障计划
//!   和未检查点日志不设置业务容量上限；回调批次只控制单次分段交付，剩余事件继续留队。恢复
//!   只接受完整的新旧快照，遇到损坏记录必须 fail closed。
//!
//! 已知风险：
//!   仿真状态机由调用方提供，其状态编码必须保持确定性；编码变化会使状态 hash 与重放轨迹变化。
//!   真实临时磁盘只证明离线故障与重开边界，不能替代真实 Campaign 宿主动作或掉电验收。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]

mod clock;
mod command;
mod domain;
mod error;
mod event;
mod fault;
mod hash;
mod host_effect_disk_store;
mod journal;
mod margin_short_dividend;
mod margin_short_dividend_oracle;
mod oracle;
mod rng;
mod sim_market;
mod simulation;
mod wallet_effect;

pub use clock::ControlledClock;
pub use command::{
    CommandGenerator, CommandGeneratorConfig, GeneratedCommand, GeneratedCommandKind,
};
pub use domain::{
    DomainCommand, DomainSimulationConfig, DomainStateMetrics, LiveDomainOracle, LiveDomainState,
    DOMAIN_ACCOUNT_IDS, DOMAIN_INSTRUMENT_IDS,
};
pub use error::{MachineError, SimError};
pub use event::{EventId, EventQueue};
pub use fault::{
    CallbackDispatcher, DeliveredCallback, FaultInjector, FaultPlan, FaultPoint, ScheduledCallback,
};
pub use hash::{hash_command, hash_state, HashDigest, TrajectoryHash};
pub use host_effect_disk_store::{
    HostEffectDiskFaultV1, HostEffectDiskStoreErrorCodeV1, HostEffectDiskStoreErrorV1,
    HostEffectDiskStoreV1,
};
pub use margin_short_dividend::{
    DividendJobRecordV1, DividendJobSpecV1, DividendWalletFaultDirectiveV1, FinancingCommandV1,
    FinancingDomainMetrics, FinancingDomainState, FinancingSimulationConfigV1,
    WalletEffectJobObservationV1, WalletShortCommitModeV1,
};
pub use margin_short_dividend_oracle::MarginShortDividendOracle;
pub use oracle::{IndependentOracle, OracleContext, OracleViolation};
pub use rng::{Seed, SplitMix64, StableNoise};
pub use simulation::{
    CrashRecord, DeterministicCommand, DeterministicMachine, RecoveryReport, Simulator, StepReceipt,
};
pub use wallet_effect::{
    WalletEffectCallbackReceiptV1, WalletEffectCallbackResultV1, WalletEffectCommandGeneratorV1,
    WalletEffectCommitModeV1, WalletEffectCrashRecordV1, WalletEffectFaultPlanV1,
    WalletEffectFaultPointV1, WalletEffectOracleV1, WalletEffectSimulationCommandV1,
    WalletEffectSimulatorV1, WalletEffectStepOutcomeV1, WalletEffectStepReceiptV1,
};
