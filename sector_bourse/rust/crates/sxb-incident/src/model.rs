//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/src/model.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   定义 incident 诊断包的全部上下文、近期动作环和失败语义值对象。
//!
//! 边界与不变量：
//!   不持有任何业务状态、正式存档或原始二进制载荷；近期动作环是唯一有容量限制的集合，
//!   淘汰时只移除最旧诊断记录并累计丢弃计数，输入失败不会修改 ring 或业务调用方对象。
//!
//! 失败语义：
//!   标识、时间范围、动作序号和 ring 占用关系在构造、推送或编码前校验并 fail closed。
//!
//! 已知风险：
//!   本 crate 不采集宿主上下文、不执行落盘或线程关闭，调用方仍需禁止把正式存档原文或未脱敏原始载荷交给构造入口。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use crate::error::IncidentCodecError;
use crate::redaction::{RedactedText, RedactionContext, SafeIdentifier, MAX_ACTION_RING_CAPACITY};
use crate::schema::Sha256Digest;

/// 游戏版本与语言上下文占位。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GameContext {
    /// 游戏版本文本，例如发行代号。
    pub version: RedactedText,
    /// 当前语言或区域设置标识。
    pub locale: SafeIdentifier,
}

/// Mod 身份、版本和加载顺序上下文占位。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ModContext {
    /// 稳定 Mod ID。
    pub mod_id: SafeIdentifier,
    /// Mod 版本文本。
    pub version: RedactedText,
    /// Mod 构建标识。
    pub build_id: SafeIdentifier,
    /// 当前加载顺序。
    pub load_order: u32,
}

/// 原生核心与 Rust 构建上下文占位。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct BuildContext {
    /// 核心发行版本文本。
    pub core_version: RedactedText,
    /// 核心构建标识。
    pub build_id: SafeIdentifier,
    /// 原生二进制摘要占位；只保存哈希，不保存二进制内容。
    pub native_hash: Sha256Digest,
}

/// ABI 版本上下文占位。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct AbiContext {
    /// 当前 ABI 版本。
    pub abi_version: u32,
    /// 读取器要求的最低 ABI 版本。
    pub minimum_abi_version: u32,
}

/// 持久化与规范编码 schema 上下文占位。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SchemaContext {
    /// 正式存档 schema 版本，仅作为诊断标量，不读取存档内容。
    pub save_schema_version: u32,
    /// 规范编码版本。
    pub canonical_encoding_version: u32,
    /// 状态模型 schema 版本。
    pub state_schema_version: u32,
}

/// 协议版本与指纹上下文占位。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ProtocolContext {
    /// 当前协议版本。
    pub protocol_version: u32,
    /// 协议定义摘要。
    pub fingerprint: Sha256Digest,
}

/// 必选环境 section；脱敏和禁止复制正式存档策略由构造器固定写入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EnvironmentContext {
    game: GameContext,
    mod_context: ModContext,
    build: BuildContext,
    abi: AbiContext,
    schema: SchemaContext,
    protocol: ProtocolContext,
    redaction: RedactionContext,
}

impl EnvironmentContext {
    /// 创建一个带 v1 固定脱敏策略的环境上下文。
    #[must_use]
    pub fn new(
        game: GameContext,
        mod_context: ModContext,
        build: BuildContext,
        abi: AbiContext,
        schema: SchemaContext,
        protocol: ProtocolContext,
    ) -> Self {
        Self {
            game,
            mod_context,
            build,
            abi,
            schema,
            protocol,
            redaction: RedactionContext::new(),
        }
    }

    pub(crate) fn from_decoded(
        game: GameContext,
        mod_context: ModContext,
        build: BuildContext,
        abi: AbiContext,
        schema: SchemaContext,
        protocol: ProtocolContext,
        redaction: RedactionContext,
    ) -> Self {
        Self {
            game,
            mod_context,
            build,
            abi,
            schema,
            protocol,
            redaction,
        }
    }

    /// 返回游戏上下文。
    #[must_use]
    pub const fn game(&self) -> &GameContext {
        &self.game
    }

    /// 返回 Mod 上下文。
    #[must_use]
    pub const fn mod_context(&self) -> &ModContext {
        &self.mod_context
    }

    /// 返回构建上下文。
    #[must_use]
    pub const fn build(&self) -> &BuildContext {
        &self.build
    }

    /// 返回 ABI 上下文。
    #[must_use]
    pub const fn abi(&self) -> AbiContext {
        self.abi
    }

    /// 返回 schema 上下文。
    #[must_use]
    pub const fn schema(&self) -> SchemaContext {
        self.schema
    }

    /// 返回协议上下文。
    #[must_use]
    pub const fn protocol(&self) -> ProtocolContext {
        self.protocol
    }

    /// 返回脱敏与正式存档排除策略。
    #[must_use]
    pub const fn redaction(&self) -> RedactionContext {
        self.redaction
    }
}

/// 可选配置上下文占位。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ConfigContext {
    /// 配置 schema 版本。
    pub config_schema_version: u32,
    /// 配置来源标识。
    pub scope_source: SafeIdentifier,
    /// 是否启用开发者诊断。
    pub developer_mode: bool,
    /// 运行时策略版本。
    pub runtime_policy_version: u64,
}

/// 可选 UI 上下文占位，记录表面、视图、焦点与最近命中控件。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct UiContext {
    /// 当前 UI 表面标识。
    pub surface: SafeIdentifier,
    /// 当前视图标识。
    pub view: SafeIdentifier,
    /// 当前焦点控件，未命中时为空。
    pub focused_control: Option<SafeIdentifier>,
    /// 最近一次命中控件，未命中时为空。
    pub last_hit_control: Option<SafeIdentifier>,
}

/// 诊断动作所属的宿主边界。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum ActionBoundary {
    /// UI 输入边界。
    UiInput = 1,
    /// JNI 调用边界。
    JniBoundary = 2,
    /// tick 推进边界。
    TickBoundary = 3,
    /// 保存边界。
    SaveBoundary = 4,
    /// 钱包副作用边界。
    WalletBoundary = 5,
    /// 分红或月报边界。
    DividendBoundary = 6,
    /// 诊断自身边界。
    Diagnostics = 7,
}

impl ActionBoundary {
    pub(crate) const fn code(self) -> u8 {
        self as u8
    }

    pub(crate) fn from_code(value: u8) -> Result<Self, IncidentCodecError> {
        match value {
            1 => Ok(Self::UiInput),
            2 => Ok(Self::JniBoundary),
            3 => Ok(Self::TickBoundary),
            4 => Ok(Self::SaveBoundary),
            5 => Ok(Self::WalletBoundary),
            6 => Ok(Self::DividendBoundary),
            7 => Ok(Self::Diagnostics),
            _ => Err(IncidentCodecError::InvalidEnum {
                field: "action.boundary",
                value,
            }),
        }
    }
}

/// 单条近期动作所处的阶段。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum ActionPhase {
    /// 动作已开始。
    Started = 1,
    /// 动作已完成。
    Completed = 2,
    /// 动作已失败。
    Failed = 3,
}

impl ActionPhase {
    pub(crate) const fn code(self) -> u8 {
        self as u8
    }

    pub(crate) fn from_code(value: u8) -> Result<Self, IncidentCodecError> {
        match value {
            1 => Ok(Self::Started),
            2 => Ok(Self::Completed),
            3 => Ok(Self::Failed),
            _ => Err(IncidentCodecError::InvalidEnum {
                field: "action.phase",
                value,
            }),
        }
    }
}

/// 单条近期诊断动作；文本只保存已脱敏摘要。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ActionRecord {
    /// 严格递增的诊断动作序号。
    pub sequence: u64,
    /// 采样时间，使用调用方注入的 Unix 毫秒。
    pub at_unix_millis: u64,
    /// 动作发生的宿主边界。
    pub boundary: ActionBoundary,
    /// 稳定动作标识。
    pub action: SafeIdentifier,
    /// 动作阶段。
    pub phase: ActionPhase,
    /// 业务操作 ID；重试应复用同一 ID。
    pub operation_id: SafeIdentifier,
    /// 尝试序号。
    pub attempt_id: u32,
    /// 可选结果码。
    pub outcome_code: Option<SafeIdentifier>,
    /// 已脱敏的单行摘要。
    pub summary: RedactedText,
}

/// 仅用于诊断的有界近期动作环。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RecentActionRing {
    capacity: u32,
    discarded_count: u64,
    actions: Vec<ActionRecord>,
}

impl RecentActionRing {
    /// 创建指定容量的空动作环。
    pub fn new(capacity: u32) -> Result<Self, IncidentCodecError> {
        validate_capacity(capacity)?;
        Ok(Self {
            capacity,
            discarded_count: 0,
            actions: Vec::new(),
        })
    }

    pub(crate) fn from_decoded(
        capacity: u32,
        discarded_count: u64,
        actions: Vec<ActionRecord>,
    ) -> Result<Self, IncidentCodecError> {
        validate_capacity(capacity)?;
        let actual = actions.len();
        let capacity_usize =
            usize::try_from(capacity).map_err(|_| IncidentCodecError::CounterOverflow)?;
        if actual > capacity_usize {
            return Err(IncidentCodecError::RingCapacityExceeded { capacity, actual });
        }
        validate_action_sequences(&actions)?;
        if discarded_count > 0 && actual != capacity_usize {
            return Err(IncidentCodecError::RingDiscardStateInvalid);
        }
        Ok(Self {
            capacity,
            discarded_count,
            actions,
        })
    }

    /// 从调用方持有的有界近期动作构造环，并按线上同一规则校验容量、序号与丢弃状态。
    ///
    /// 该入口供生产诊断 owner 把 flight recorder 的保留窗口投影为 incident 动作环；
    /// 已有动作必须按序号严格递增且数量不超过容量，发生丢弃时窗口必须填满容量。
    pub fn from_retained(
        capacity: u32,
        discarded_count: u64,
        actions: Vec<ActionRecord>,
    ) -> Result<Self, IncidentCodecError> {
        Self::from_decoded(capacity, discarded_count, actions)
    }

    /// 追加一条动作；容量满时淘汰最旧诊断记录并累计丢弃数。
    pub fn push(
        &mut self,
        action: ActionRecord,
    ) -> Result<Option<ActionRecord>, IncidentCodecError> {
        if let Some(previous) = self.actions.last() {
            if action.sequence <= previous.sequence {
                return Err(IncidentCodecError::ActionSequenceNotIncreasing {
                    previous: previous.sequence,
                    current: action.sequence,
                });
            }
        }
        let capacity_usize =
            usize::try_from(self.capacity).map_err(|_| IncidentCodecError::CounterOverflow)?;
        if self.actions.len() < capacity_usize {
            self.actions.push(action);
            return Ok(None);
        }

        let next_discarded = self
            .discarded_count
            .checked_add(1)
            .ok_or(IncidentCodecError::CounterOverflow)?;
        let removed = if self.actions.is_empty() {
            None
        } else {
            Some(self.actions.remove(0))
        };
        self.discarded_count = next_discarded;
        self.actions.push(action);
        Ok(removed)
    }

    pub(crate) fn validate_canonical(&self) -> Result<(), IncidentCodecError> {
        validate_capacity(self.capacity)?;
        let capacity_usize =
            usize::try_from(self.capacity).map_err(|_| IncidentCodecError::CounterOverflow)?;
        if self.actions.len() > capacity_usize {
            return Err(IncidentCodecError::RingCapacityExceeded {
                capacity: self.capacity,
                actual: self.actions.len(),
            });
        }
        validate_action_sequences(&self.actions)?;
        if self.discarded_count > 0 && self.actions.len() != capacity_usize {
            return Err(IncidentCodecError::RingDiscardStateInvalid);
        }
        Ok(())
    }

    /// 返回 ring 容量。
    #[must_use]
    pub const fn capacity(&self) -> u32 {
        self.capacity
    }

    /// 返回累计被淘汰的最旧诊断记录数量。
    #[must_use]
    pub const fn discarded_count(&self) -> u64 {
        self.discarded_count
    }

    /// 返回当前保留的动作数量。
    #[must_use]
    pub fn len(&self) -> usize {
        self.actions.len()
    }

    /// 返回当前是否没有动作。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.actions.is_empty()
    }

    /// 返回按序号递增排列的当前动作窗口。
    #[must_use]
    pub fn actions(&self) -> &[ActionRecord] {
        &self.actions
    }
}

pub(crate) fn validate_capacity(capacity: u32) -> Result<(), IncidentCodecError> {
    if capacity == 0 || capacity > MAX_ACTION_RING_CAPACITY {
        return Err(IncidentCodecError::RingCapacityInvalid { capacity });
    }
    Ok(())
}

fn validate_action_sequences(actions: &[ActionRecord]) -> Result<(), IncidentCodecError> {
    let mut previous: Option<u64> = None;
    for action in actions {
        if let Some(last) = previous {
            if action.sequence <= last {
                return Err(IncidentCodecError::ActionSequenceNotIncreasing {
                    previous: last,
                    current: action.sequence,
                });
            }
        }
        previous = Some(action.sequence);
    }
    Ok(())
}

/// 失败严重度。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum FailureSeverity {
    /// 仅信息。
    Info = 1,
    /// 需要关注但未失败。
    Warning = 2,
    /// 操作失败但可处理。
    Error = 3,
    /// 致命失败。
    Fatal = 4,
}

impl FailureSeverity {
    pub(crate) const fn code(self) -> u8 {
        self as u8
    }

    pub(crate) fn from_code(value: u8) -> Result<Self, IncidentCodecError> {
        match value {
            1 => Ok(Self::Info),
            2 => Ok(Self::Warning),
            3 => Ok(Self::Error),
            4 => Ok(Self::Fatal),
            _ => Err(IncidentCodecError::InvalidEnum {
                field: "failure.severity",
                value,
            }),
        }
    }
}

/// 失败后的可恢复边界。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum FailureRecoverability {
    /// 可在当前会话内重试或修正后继续。
    Recoverable = 1,
    /// 需要重开或重载会话。
    RestartRequired = 2,
    /// 当前会话需保持只读。
    ReadOnly = 3,
    /// 无法通过当前流程恢复。
    Unrecoverable = 4,
}

impl FailureRecoverability {
    pub(crate) const fn code(self) -> u8 {
        self as u8
    }

    pub(crate) fn from_code(value: u8) -> Result<Self, IncidentCodecError> {
        match value {
            1 => Ok(Self::Recoverable),
            2 => Ok(Self::RestartRequired),
            3 => Ok(Self::ReadOnly),
            4 => Ok(Self::Unrecoverable),
            _ => Err(IncidentCodecError::InvalidEnum {
                field: "failure.recoverability",
                value,
            }),
        }
    }
}

/// 失败对业务状态影响的诊断声明。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum BusinessStateEffect {
    /// 已验证业务状态未变化。
    Unchanged = 1,
    /// 候选变化已回滚。
    RolledBack = 2,
    /// 当前无法证明业务状态是否变化。
    Unknown = 3,
}

impl BusinessStateEffect {
    pub(crate) const fn code(self) -> u8 {
        self as u8
    }

    pub(crate) fn from_code(value: u8) -> Result<Self, IncidentCodecError> {
        match value {
            1 => Ok(Self::Unchanged),
            2 => Ok(Self::RolledBack),
            3 => Ok(Self::Unknown),
            _ => Err(IncidentCodecError::InvalidEnum {
                field: "failure.business_state_effect",
                value,
            }),
        }
    }
}

/// 失败所属操作 ID 与尝试序号。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FailureOperation {
    /// 同一业务操作跨重试共享的 ID。
    pub operation_id: SafeIdentifier,
    /// 独立尝试序号。
    pub attempt_id: u32,
}

/// 结构化重试语义。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RetrySemantics {
    /// 是否允许重试。
    pub retryable: bool,
    /// 是否必须以相同请求进行幂等重放。
    pub idempotent_replay: bool,
    /// 重试时是否必须复用同一 `operation_id`。
    pub same_operation_id_required: bool,
}

/// 必选 failure section；覆盖稳定原因、玩家文案键、恢复与重试语义和重复累计。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FailureSemantics {
    /// 稳定 incident ID。
    pub incident_id: SafeIdentifier,
    /// 稳定机器可读原因码。
    pub reason_code: SafeIdentifier,
    /// 玩家可读文案的本地化键。
    pub player_message_key: SafeIdentifier,
    /// 失败严重度。
    pub severity: FailureSeverity,
    /// 失败可恢复性。
    pub recoverability: FailureRecoverability,
    /// 对业务状态影响的声明。
    pub business_state_effect: BusinessStateEffect,
    /// 操作 ID 与尝试序号。
    pub operation: FailureOperation,
    /// 重试语义。
    pub retry: RetrySemantics,
    /// 首次观测时间，使用调用方注入的 Unix 毫秒。
    pub first_seen_unix_millis: u64,
    /// 最近一次观测时间，使用调用方注入的 Unix 毫秒。
    pub last_seen_unix_millis: u64,
    /// 同一 incident 的累计发生次数。
    pub occurrence_count: u64,
    /// 已脱敏的单行失败摘要。
    pub summary: RedactedText,
}

impl FailureSemantics {
    /// 构造并校验首次/最后时间和累计次数。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        incident_id: SafeIdentifier,
        reason_code: SafeIdentifier,
        player_message_key: SafeIdentifier,
        severity: FailureSeverity,
        recoverability: FailureRecoverability,
        business_state_effect: BusinessStateEffect,
        operation: FailureOperation,
        retry: RetrySemantics,
        first_seen_unix_millis: u64,
        last_seen_unix_millis: u64,
        occurrence_count: u64,
        summary: RedactedText,
    ) -> Result<Self, IncidentCodecError> {
        let value = Self {
            incident_id,
            reason_code,
            player_message_key,
            severity,
            recoverability,
            business_state_effect,
            operation,
            retry,
            first_seen_unix_millis,
            last_seen_unix_millis,
            occurrence_count,
            summary,
        };
        value.validate_canonical()?;
        Ok(value)
    }

    /// 记录一次重复发生，保持首次时间不变并更新最后时间与累计次数。
    pub fn observe_repetition(&mut self, at_unix_millis: u64) -> Result<(), IncidentCodecError> {
        if self.occurrence_count == 0 {
            return Err(IncidentCodecError::ZeroOccurrenceCount);
        }
        if self.first_seen_unix_millis > self.last_seen_unix_millis {
            return Err(IncidentCodecError::InvalidTimeRange {
                first: self.first_seen_unix_millis,
                last: self.last_seen_unix_millis,
            });
        }
        if at_unix_millis < self.last_seen_unix_millis {
            return Err(IncidentCodecError::RepetitionTimeRegression {
                previous: self.last_seen_unix_millis,
                current: at_unix_millis,
            });
        }
        let next = self
            .occurrence_count
            .checked_add(1)
            .ok_or(IncidentCodecError::CounterOverflow)?;
        self.last_seen_unix_millis = at_unix_millis;
        self.occurrence_count = next;
        Ok(())
    }

    pub(crate) fn validate_canonical(&self) -> Result<(), IncidentCodecError> {
        if self.occurrence_count == 0 {
            return Err(IncidentCodecError::ZeroOccurrenceCount);
        }
        if self.first_seen_unix_millis > self.last_seen_unix_millis {
            return Err(IncidentCodecError::InvalidTimeRange {
                first: self.first_seen_unix_millis,
                last: self.last_seen_unix_millis,
            });
        }
        self.incident_id.validate_canonical("failure.incident_id")?;
        self.reason_code.validate_canonical("failure.reason_code")?;
        self.player_message_key
            .validate_canonical("failure.player_message_key")?;
        self.operation
            .operation_id
            .validate_canonical("failure.operation_id")?;
        self.summary.validate_canonical("failure.summary")?;
        Ok(())
    }
}

pub(crate) fn validate_environment_context(
    environment: &EnvironmentContext,
) -> Result<(), IncidentCodecError> {
    environment
        .game
        .version
        .validate_canonical("environment.game.version")?;
    environment
        .game
        .locale
        .validate_canonical("environment.game.locale")?;
    environment
        .mod_context
        .mod_id
        .validate_canonical("environment.mod.mod_id")?;
    environment
        .mod_context
        .version
        .validate_canonical("environment.mod.version")?;
    environment
        .mod_context
        .build_id
        .validate_canonical("environment.mod.build_id")?;
    environment
        .build
        .core_version
        .validate_canonical("environment.build.core_version")?;
    environment
        .build
        .build_id
        .validate_canonical("environment.build.build_id")?;
    environment.redaction.validate_canonical()?;
    Ok(())
}
