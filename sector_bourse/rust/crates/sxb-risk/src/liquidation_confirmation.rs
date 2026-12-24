//! 硬强平前的多有效 tick 风险确认门。
//!
//! 该组件只消费风险状态、风险快照证据和“该 tick 是否可作为风险价”的熔断结论。它把首次硬线
//! 突破保持为待确认状态，第二个更晚的有效突破 tick 才允许创建强平计划；异常报价 tick 只提供
//! 展示证据，不增加确认计数，也不清除已经存在的突破进度。风险恢复时立即清空确认，防止后续
//! 再次越线沿用旧确认。
//!
//! 本模块不计算保证金、不判断熔断、不创建订单或计划、不修改账本，也不访问游戏 API；它提供
//! 严格 canonical snapshot codec，物理持久化由 live runtime 的 HISTORY 快照负责。
//! 风险快照哈希和熔断有效性由对应 owner 生成和验证；本组件只负责确认状态机和幂等观察。
//!
//! 最近修改：2026-12-08 06:31:23 +08:00

use std::error::Error;
use std::fmt::{Display, Formatter};

use serde::{Deserialize, Serialize};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};

use crate::{LiquidationRiskEvidenceV1, StockRiskStatusV1};
use sxb_types::GenerationId;

/// 当前硬强平确认状态机的 schema 版本。
pub const LIQUIDATION_CONFIRMATION_SCHEMA_VERSION: u32 = 1;

/// 确认门输入或状态转换的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationConfirmationErrorCode {
    /// 账户、策略或证据身份与状态绑定不一致。
    IdentityMismatch,
    /// 策略要求的有效 tick 数无效。
    InvalidPolicy,
    /// 风险证据 tick 与观察 tick 不一致，或时间倒退。
    InvalidObservation,
    /// 同一 tick 出现不同证据或状态身份。
    ObservationIdentityConflict,
    /// 持久化状态结构、身份或派生字段无效。
    InvalidSnapshot,
}

/// 确认门的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LiquidationConfirmationError {
    code: LiquidationConfirmationErrorCode,
    field: &'static str,
}

impl LiquidationConfirmationError {
    const fn new(code: LiquidationConfirmationErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    /// 返回失败类别。
    #[must_use]
    pub const fn code(self) -> LiquidationConfirmationErrorCode {
        self.code
    }

    /// 返回失败字段。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }
}

impl Display for LiquidationConfirmationError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?} failure at {}", self.code, self.field)
    }
}

impl Error for LiquidationConfirmationError {}

/// 硬强平确认策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LiquidationConfirmationPolicyV1 {
    schema_version: u32,
    required_valid_ticks: u8,
}

impl LiquidationConfirmationPolicyV1 {
    /// 创建一个要求 2 至 4 个有效 tick 的确认策略。
    pub fn new(required_valid_ticks: u8) -> Result<Self, LiquidationConfirmationError> {
        if !(2..=4).contains(&required_valid_ticks) {
            return Err(LiquidationConfirmationError::new(
                LiquidationConfirmationErrorCode::InvalidPolicy,
                "requiredValidTicks",
            ));
        }
        Ok(Self {
            schema_version: LIQUIDATION_CONFIRMATION_SCHEMA_VERSION,
            required_valid_ticks,
        })
    }

    /// 返回当前产品要求的两个有效 tick 策略。
    pub const fn current_default() -> Self {
        Self {
            schema_version: LIQUIDATION_CONFIRMATION_SCHEMA_VERSION,
            required_valid_ticks: 2,
        }
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(self) -> u32 {
        self.schema_version
    }

    /// 返回确认所需的有效突破 tick 数。
    #[must_use]
    pub const fn required_valid_ticks(self) -> u8 {
        self.required_valid_ticks
    }
}

/// 单个风险观察及其风险价资格。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationConfirmationInputV1 {
    account_id: String,
    risk_policy_id: String,
    status: StockRiskStatusV1,
    risk_evidence: LiquidationRiskEvidenceV1,
    risk_price_valid: bool,
}

impl LiquidationConfirmationInputV1 {
    /// 创建一个已绑定账户、策略和风险证据的观察。
    pub fn new(
        account_id: String,
        risk_policy_id: String,
        status: StockRiskStatusV1,
        risk_evidence: LiquidationRiskEvidenceV1,
        risk_price_valid: bool,
    ) -> Result<Self, LiquidationConfirmationError> {
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            risk_policy_id: require_identifier(risk_policy_id, "riskPolicyId", 96)?,
            status,
            risk_evidence,
            risk_price_valid,
        })
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回风险状态。
    #[must_use]
    pub const fn status(&self) -> StockRiskStatusV1 {
        self.status
    }

    /// 返回风险证据。
    #[must_use]
    pub const fn risk_evidence(&self) -> &LiquidationRiskEvidenceV1 {
        &self.risk_evidence
    }

    /// 判断当前 tick 是否可作为风险价。
    #[must_use]
    pub const fn risk_price_valid(&self) -> bool {
        self.risk_price_valid
    }
}

/// 单次确认观察的结果状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LiquidationConfirmationStatusV1 {
    /// 当前没有硬线突破。
    NotBreached,
    /// 已有首个有效突破，等待下一个有效 tick。
    PendingNextTick,
    /// 已达到有效 tick 数，可创建或复用强平计划。
    Confirmed,
    /// 已确认状态在后续有效 tick 上继续保持。
    StillConfirmed,
    /// 异常报价 tick 被忽略，未增加确认计数。
    InvalidPriceIgnored,
    /// 风险恢复并清空了待确认或已确认状态。
    ResetByRecovery,
    /// 完全相同的风险证据重复提交，返回原结果。
    Replayed,
}

impl LiquidationConfirmationStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::NotBreached => "NOT_BREACHED",
            Self::PendingNextTick => "PENDING_NEXT_TICK",
            Self::Confirmed => "CONFIRMED",
            Self::StillConfirmed => "STILL_CONFIRMED",
            Self::InvalidPriceIgnored => "INVALID_PRICE_IGNORED",
            Self::ResetByRecovery => "RESET_BY_RECOVERY",
            Self::Replayed => "REPLAYED",
        }
    }
}

/// 一次确认观察的稳定结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationConfirmationResultV1 {
    status: LiquidationConfirmationStatusV1,
    account_id: String,
    risk_policy_id: String,
    observation_tick: i64,
    valid_breach_ticks: u8,
    first_breach_tick: Option<i64>,
    confirmed_tick: Option<i64>,
    can_create_or_reuse_plan: bool,
}

impl LiquidationConfirmationResultV1 {
    /// 返回结果状态。
    #[must_use]
    pub const fn status(&self) -> LiquidationConfirmationStatusV1 {
        self.status
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回本次观察 tick。
    #[must_use]
    pub const fn observation_tick(&self) -> i64 {
        self.observation_tick
    }

    /// 返回当前累计有效突破 tick 数。
    #[must_use]
    pub const fn valid_breach_ticks(&self) -> u8 {
        self.valid_breach_ticks
    }

    /// 返回首个有效突破 tick。
    #[must_use]
    pub const fn first_breach_tick(&self) -> Option<i64> {
        self.first_breach_tick
    }

    /// 返回完成确认的 tick。
    #[must_use]
    pub const fn confirmed_tick(&self) -> Option<i64> {
        self.confirmed_tick
    }

    /// 判断调用方现在是否可以创建或复用强平计划。
    #[must_use]
    pub const fn can_create_or_reuse_plan(&self) -> bool {
        self.can_create_or_reuse_plan
    }
}

/// 由调用方持有的单账户确认状态机。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidationConfirmationStateV1 {
    schema_version: u32,
    account_id: String,
    risk_policy_id: String,
    policy: LiquidationConfirmationPolicyV1,
    valid_breach_ticks: u8,
    first_breach_tick: Option<i64>,
    confirmed_tick: Option<i64>,
    last_evidence: Option<LiquidationRiskEvidenceV1>,
    last_status: Option<StockRiskStatusV1>,
    last_risk_price_valid: Option<bool>,
    last_result: Option<LiquidationConfirmationResultV1>,
}

impl LiquidationConfirmationStateV1 {
    /// 为单个账户和风险策略创建空确认状态。
    pub fn new(
        account_id: String,
        risk_policy_id: String,
        policy: LiquidationConfirmationPolicyV1,
    ) -> Result<Self, LiquidationConfirmationError> {
        Ok(Self {
            schema_version: LIQUIDATION_CONFIRMATION_SCHEMA_VERSION,
            account_id: require_identifier(account_id, "accountId", 64)?,
            risk_policy_id: require_identifier(risk_policy_id, "riskPolicyId", 96)?,
            policy,
            valid_breach_ticks: 0,
            first_breach_tick: None,
            confirmed_tick: None,
            last_evidence: None,
            last_status: None,
            last_risk_price_valid: None,
            last_result: None,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回确认策略。
    #[must_use]
    pub const fn policy(&self) -> LiquidationConfirmationPolicyV1 {
        self.policy
    }

    /// 返回当前累计有效突破 tick 数。
    #[must_use]
    pub const fn valid_breach_ticks(&self) -> u8 {
        self.valid_breach_ticks
    }

    /// 返回首个有效突破 tick。
    #[must_use]
    pub const fn first_breach_tick(&self) -> Option<i64> {
        self.first_breach_tick
    }

    /// 返回完成确认的 tick。
    #[must_use]
    pub const fn confirmed_tick(&self) -> Option<i64> {
        self.confirmed_tick
    }

    /// 判断当前是否已确认。
    #[must_use]
    pub const fn is_confirmed(&self) -> bool {
        self.confirmed_tick.is_some()
    }

    /// 返回最近一次接受的证据。
    #[must_use]
    pub const fn last_evidence(&self) -> Option<&LiquidationRiskEvidenceV1> {
        self.last_evidence.as_ref()
    }

    /// 返回最近一次结果。
    #[must_use]
    pub const fn last_result(&self) -> Option<&LiquidationConfirmationResultV1> {
        self.last_result.as_ref()
    }

    /// 消费一个风险观察并推进确认状态。
    pub fn observe(
        &mut self,
        input: &LiquidationConfirmationInputV1,
    ) -> Result<LiquidationConfirmationResultV1, LiquidationConfirmationError> {
        self.validate_identity(input)?;
        let tick = input.risk_evidence.as_of_tick();

        if let (Some(previous), Some(result)) = (&self.last_evidence, &self.last_result) {
            if previous.snapshot_hash() == input.risk_evidence.snapshot_hash()
                && previous.state_generation() == input.risk_evidence.state_generation()
                && previous.as_of_tick() == tick
            {
                if result.account_id != input.account_id
                    || result.risk_policy_id != input.risk_policy_id
                    || self.last_status != Some(input.status)
                    || self.last_risk_price_valid != Some(input.risk_price_valid)
                {
                    return Err(LiquidationConfirmationError::new(
                        LiquidationConfirmationErrorCode::ObservationIdentityConflict,
                        "observation.identity",
                    ));
                }
                let mut replay = result.clone();
                replay.status = LiquidationConfirmationStatusV1::Replayed;
                return Ok(replay);
            }
            if tick < previous.as_of_tick()
                || input.risk_evidence.state_generation() < previous.state_generation()
            {
                return Err(LiquidationConfirmationError::new(
                    LiquidationConfirmationErrorCode::InvalidObservation,
                    "riskEvidence.order",
                ));
            }
            if tick == previous.as_of_tick() {
                return Err(LiquidationConfirmationError::new(
                    LiquidationConfirmationErrorCode::ObservationIdentityConflict,
                    "riskEvidence.asOfTick",
                ));
            }
        }

        self.last_evidence = Some(input.risk_evidence.clone());
        self.last_status = Some(input.status);
        self.last_risk_price_valid = Some(input.risk_price_valid);
        let result = if !input.risk_price_valid {
            self.result(
                LiquidationConfirmationStatusV1::InvalidPriceIgnored,
                tick,
                false,
            )
        } else if !is_liquidation_required(input.status) {
            let was_active = self.valid_breach_ticks > 0 || self.is_confirmed();
            self.valid_breach_ticks = 0;
            self.first_breach_tick = None;
            self.confirmed_tick = None;
            self.result(
                if was_active {
                    LiquidationConfirmationStatusV1::ResetByRecovery
                } else {
                    LiquidationConfirmationStatusV1::NotBreached
                },
                tick,
                false,
            )
        } else if self.is_confirmed() {
            self.result(LiquidationConfirmationStatusV1::StillConfirmed, tick, true)
        } else {
            if self.first_breach_tick.is_none() {
                self.first_breach_tick = Some(tick);
            }
            self.valid_breach_ticks = self.valid_breach_ticks.checked_add(1).ok_or_else(|| {
                LiquidationConfirmationError::new(
                    LiquidationConfirmationErrorCode::InvalidObservation,
                    "validBreachTicks",
                )
            })?;
            if self.valid_breach_ticks >= self.policy.required_valid_ticks {
                self.confirmed_tick = Some(tick);
                self.result(LiquidationConfirmationStatusV1::Confirmed, tick, true)
            } else {
                self.result(
                    LiquidationConfirmationStatusV1::PendingNextTick,
                    tick,
                    false,
                )
            }
        };
        self.last_result = Some(result.clone());
        Ok(result)
    }

    fn validate_identity(
        &self,
        input: &LiquidationConfirmationInputV1,
    ) -> Result<(), LiquidationConfirmationError> {
        if self.account_id != input.account_id || self.risk_policy_id != input.risk_policy_id {
            return Err(LiquidationConfirmationError::new(
                LiquidationConfirmationErrorCode::IdentityMismatch,
                "observation.identity",
            ));
        }
        Ok(())
    }

    fn result(
        &self,
        status: LiquidationConfirmationStatusV1,
        tick: i64,
        can_create_or_reuse_plan: bool,
    ) -> LiquidationConfirmationResultV1 {
        LiquidationConfirmationResultV1 {
            status,
            account_id: self.account_id.clone(),
            risk_policy_id: self.risk_policy_id.clone(),
            observation_tick: tick,
            valid_breach_ticks: self.valid_breach_ticks,
            first_breach_tick: self.first_breach_tick,
            confirmed_tick: self.confirmed_tick,
            can_create_or_reuse_plan,
        }
    }
}

const fn is_liquidation_required(status: StockRiskStatusV1) -> bool {
    matches!(status, StockRiskStatusV1::LiquidationRequired)
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, LiquidationConfirmationError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(LiquidationConfirmationError::new(
            LiquidationConfirmationErrorCode::IdentityMismatch,
            field,
        ));
    }
    Ok(value)
}

/// 将确认状态编码为严格 canonical JSON。
pub fn encode_liquidation_confirmation_state(
    state: &LiquidationConfirmationStateV1,
) -> Result<String, LiquidationConfirmationError> {
    validate_persisted_state(state)?;
    serde_json::to_string(&confirmation_state_dto(state))
        .map_err(|_| snapshot_error("snapshot.encode"))
}

/// 从严格 canonical JSON 恢复确认状态。
pub fn decode_liquidation_confirmation_state(
    source: &str,
) -> Result<LiquidationConfirmationStateV1, LiquidationConfirmationError> {
    if source.is_empty() || source.len() > 1024 * 1024 {
        return Err(snapshot_error("snapshot.size"));
    }
    let value: ConfirmationStateDto =
        serde_json::from_str(source).map_err(|_| snapshot_error("snapshot.json"))?;
    if value.schema_version != LIQUIDATION_CONFIRMATION_SCHEMA_VERSION {
        return Err(snapshot_error("snapshot.schemaVersion"));
    }
    let policy = LiquidationConfirmationPolicyV1::new(value.policy.required_valid_ticks)?;
    let last_evidence = value
        .last_evidence
        .map(|evidence| -> Result<_, LiquidationConfirmationError> {
            let generation = GenerationId::parse(&evidence.state_generation)
                .map_err(|_| snapshot_error("snapshot.lastEvidence.stateGeneration"))?;
            LiquidationRiskEvidenceV1::new(evidence.as_of_tick, generation, evidence.snapshot_hash)
                .map_err(|_| snapshot_error("snapshot.lastEvidence"))
        })
        .transpose()?;
    let last_status = value
        .last_status
        .as_deref()
        .map(parse_stock_risk_status)
        .transpose()?;
    let last_result = value.last_result.map(parse_result).transpose()?;
    let state = LiquidationConfirmationStateV1 {
        schema_version: LIQUIDATION_CONFIRMATION_SCHEMA_VERSION,
        account_id: require_identifier(value.account_id, "accountId", 64)?,
        risk_policy_id: require_identifier(value.risk_policy_id, "riskPolicyId", 96)?,
        policy,
        valid_breach_ticks: value.valid_breach_ticks,
        first_breach_tick: value.first_breach_tick,
        confirmed_tick: value.confirmed_tick,
        last_evidence,
        last_status,
        last_risk_price_valid: value.last_risk_price_valid,
        last_result,
    };
    validate_persisted_state(&state)?;
    if encode_liquidation_confirmation_state(&state)? != source {
        return Err(snapshot_error("snapshot.nonCanonical"));
    }
    Ok(state)
}

/// 将强平确认状态编码为版本化强类型二进制快照。
pub fn encode_liquidation_confirmation_state_binary(
    state: &LiquidationConfirmationStateV1,
) -> Result<Vec<u8>, LiquidationConfirmationError> {
    validate_persisted_state(state)?;
    encode_binary_snapshot(
        BinarySnapshotKind::LiquidationConfirmation,
        &confirmation_state_dto(state),
        1024 * 1024,
    )
    .map_err(|_| snapshot_error("snapshot.binaryEncode"))
}

/// 从版本化强类型二进制快照恢复强平确认状态。
pub fn decode_liquidation_confirmation_state_binary(
    source: &[u8],
) -> Result<LiquidationConfirmationStateV1, LiquidationConfirmationError> {
    let value: ConfirmationStateDto = decode_binary_snapshot(
        BinarySnapshotKind::LiquidationConfirmation,
        source,
        1024 * 1024,
    )
    .map_err(|_| snapshot_error("snapshot.binaryDecode"))?;
    if value.schema_version != LIQUIDATION_CONFIRMATION_SCHEMA_VERSION {
        return Err(snapshot_error("snapshot.schemaVersion"));
    }
    let policy = LiquidationConfirmationPolicyV1::new(value.policy.required_valid_ticks)?;
    let last_evidence = value
        .last_evidence
        .map(|evidence| -> Result<_, LiquidationConfirmationError> {
            let generation = GenerationId::parse(&evidence.state_generation)
                .map_err(|_| snapshot_error("snapshot.lastEvidence.stateGeneration"))?;
            LiquidationRiskEvidenceV1::new(evidence.as_of_tick, generation, evidence.snapshot_hash)
                .map_err(|_| snapshot_error("snapshot.lastEvidence"))
        })
        .transpose()?;
    let last_status = value
        .last_status
        .as_deref()
        .map(parse_stock_risk_status)
        .transpose()?;
    let last_result = value.last_result.map(parse_result).transpose()?;
    let state = LiquidationConfirmationStateV1 {
        schema_version: LIQUIDATION_CONFIRMATION_SCHEMA_VERSION,
        account_id: require_identifier(value.account_id, "accountId", 64)?,
        risk_policy_id: require_identifier(value.risk_policy_id, "riskPolicyId", 96)?,
        policy,
        valid_breach_ticks: value.valid_breach_ticks,
        first_breach_tick: value.first_breach_tick,
        confirmed_tick: value.confirmed_tick,
        last_evidence,
        last_status,
        last_risk_price_valid: value.last_risk_price_valid,
        last_result,
    };
    validate_persisted_state(&state)?;
    Ok(state)
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfirmationStateDto {
    schema_version: u32,
    account_id: String,
    risk_policy_id: String,
    policy: ConfirmationPolicyDto,
    valid_breach_ticks: u8,
    first_breach_tick: Option<i64>,
    confirmed_tick: Option<i64>,
    last_evidence: Option<ConfirmationEvidenceDto>,
    last_status: Option<String>,
    last_risk_price_valid: Option<bool>,
    last_result: Option<ConfirmationResultDto>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfirmationPolicyDto {
    schema_version: u32,
    required_valid_ticks: u8,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfirmationEvidenceDto {
    as_of_tick: i64,
    state_generation: String,
    snapshot_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfirmationResultDto {
    status: String,
    account_id: String,
    risk_policy_id: String,
    observation_tick: i64,
    valid_breach_ticks: u8,
    first_breach_tick: Option<i64>,
    confirmed_tick: Option<i64>,
    can_create_or_reuse_plan: bool,
}

fn confirmation_state_dto(state: &LiquidationConfirmationStateV1) -> ConfirmationStateDto {
    ConfirmationStateDto {
        schema_version: state.schema_version,
        account_id: state.account_id.clone(),
        risk_policy_id: state.risk_policy_id.clone(),
        policy: ConfirmationPolicyDto {
            schema_version: state.policy.schema_version,
            required_valid_ticks: state.policy.required_valid_ticks,
        },
        valid_breach_ticks: state.valid_breach_ticks,
        first_breach_tick: state.first_breach_tick,
        confirmed_tick: state.confirmed_tick,
        last_evidence: state
            .last_evidence
            .as_ref()
            .map(|evidence| ConfirmationEvidenceDto {
                as_of_tick: evidence.as_of_tick(),
                state_generation: evidence.state_generation().to_string(),
                snapshot_hash: evidence.snapshot_hash().to_owned(),
            }),
        last_status: state.last_status.map(|status| status.as_str().to_owned()),
        last_risk_price_valid: state.last_risk_price_valid,
        last_result: state
            .last_result
            .as_ref()
            .map(|result| ConfirmationResultDto {
                status: result.status.as_str().to_owned(),
                account_id: result.account_id.clone(),
                risk_policy_id: result.risk_policy_id.clone(),
                observation_tick: result.observation_tick,
                valid_breach_ticks: result.valid_breach_ticks,
                first_breach_tick: result.first_breach_tick,
                confirmed_tick: result.confirmed_tick,
                can_create_or_reuse_plan: result.can_create_or_reuse_plan,
            }),
    }
}

fn parse_result(
    value: ConfirmationResultDto,
) -> Result<LiquidationConfirmationResultV1, LiquidationConfirmationError> {
    Ok(LiquidationConfirmationResultV1 {
        status: parse_confirmation_status(&value.status)?,
        account_id: require_identifier(value.account_id, "accountId", 64)?,
        risk_policy_id: require_identifier(value.risk_policy_id, "riskPolicyId", 96)?,
        observation_tick: value.observation_tick,
        valid_breach_ticks: value.valid_breach_ticks,
        first_breach_tick: value.first_breach_tick,
        confirmed_tick: value.confirmed_tick,
        can_create_or_reuse_plan: value.can_create_or_reuse_plan,
    })
}

fn validate_persisted_state(
    state: &LiquidationConfirmationStateV1,
) -> Result<(), LiquidationConfirmationError> {
    if state.schema_version != LIQUIDATION_CONFIRMATION_SCHEMA_VERSION
        || state.policy.schema_version != LIQUIDATION_CONFIRMATION_SCHEMA_VERSION
        || state.policy.required_valid_ticks < 2
        || state.policy.required_valid_ticks > 4
        || state.valid_breach_ticks > state.policy.required_valid_ticks
        || state.first_breach_tick.is_some_and(|tick| tick < 0)
        || state.confirmed_tick.is_some_and(|tick| tick < 0)
    {
        return Err(snapshot_error("snapshot.policy"));
    }
    if let (Some(first), Some(confirmed)) = (state.first_breach_tick, state.confirmed_tick) {
        if confirmed < first {
            return Err(snapshot_error("snapshot.confirmedTick"));
        }
    }
    let coupling = (
        state.last_evidence.is_some(),
        state.last_status.is_some(),
        state.last_risk_price_valid.is_some(),
        state.last_result.is_some(),
    );
    if coupling != (true, true, true, true) && coupling != (false, false, false, false) {
        return Err(snapshot_error("snapshot.lastObservation"));
    }
    if state.confirmed_tick.is_some()
        && (state.first_breach_tick.is_none()
            || state.valid_breach_ticks < state.policy.required_valid_ticks)
    {
        return Err(snapshot_error("snapshot.confirmedCoupling"));
    }
    if state.last_evidence.is_none() {
        return Ok(());
    }
    let evidence = state
        .last_evidence
        .as_ref()
        .ok_or_else(|| snapshot_error("snapshot.lastEvidence"))?;
    let result = state
        .last_result
        .as_ref()
        .ok_or_else(|| snapshot_error("snapshot.lastResult"))?;
    if result.account_id != state.account_id
        || result.risk_policy_id != state.risk_policy_id
        || result.observation_tick != evidence.as_of_tick()
        || result.valid_breach_ticks != state.valid_breach_ticks
        || result.first_breach_tick != state.first_breach_tick
        || result.confirmed_tick != state.confirmed_tick
        || result.can_create_or_reuse_plan != state.confirmed_tick.is_some()
        || result.status == LiquidationConfirmationStatusV1::Replayed
    {
        return Err(snapshot_error("snapshot.resultCoupling"));
    }
    if let Some(status) = state.last_status {
        if state.confirmed_tick.is_some() && !is_liquidation_required(status) {
            return Err(snapshot_error("snapshot.statusCoupling"));
        }
    }
    Ok(())
}

fn parse_stock_risk_status(value: &str) -> Result<StockRiskStatusV1, LiquidationConfirmationError> {
    match value {
        "NO_EXPOSURE" => Ok(StockRiskStatusV1::NoExposure),
        "HEALTHY" => Ok(StockRiskStatusV1::Healthy),
        "WARNING" => Ok(StockRiskStatusV1::Warning),
        "MARGIN_CALL" => Ok(StockRiskStatusV1::MarginCall),
        "LIQUIDATION_REQUIRED" => Ok(StockRiskStatusV1::LiquidationRequired),
        _ => Err(snapshot_error("snapshot.lastStatus")),
    }
}

fn parse_confirmation_status(
    value: &str,
) -> Result<LiquidationConfirmationStatusV1, LiquidationConfirmationError> {
    match value {
        "NOT_BREACHED" => Ok(LiquidationConfirmationStatusV1::NotBreached),
        "PENDING_NEXT_TICK" => Ok(LiquidationConfirmationStatusV1::PendingNextTick),
        "CONFIRMED" => Ok(LiquidationConfirmationStatusV1::Confirmed),
        "STILL_CONFIRMED" => Ok(LiquidationConfirmationStatusV1::StillConfirmed),
        "INVALID_PRICE_IGNORED" => Ok(LiquidationConfirmationStatusV1::InvalidPriceIgnored),
        "RESET_BY_RECOVERY" => Ok(LiquidationConfirmationStatusV1::ResetByRecovery),
        _ => Err(snapshot_error("snapshot.result.status")),
    }
}

fn snapshot_error(field: &'static str) -> LiquidationConfirmationError {
    LiquidationConfirmationError::new(LiquidationConfirmationErrorCode::InvalidSnapshot, field)
}
