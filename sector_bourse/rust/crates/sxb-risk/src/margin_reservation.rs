//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-risk/src/margin_reservation.rs
//! Crate：sxb-risk
//!
//! 职责：
//!   维护单账户、单保存代、单风险策略下的影子保证金容量预占，提供稳定命令幂等、部分消费结算、
//!   版本化快照和规范 SHA-256。该账本是后续订单预占的风险容量子账，不是现金、持仓或会计分录。
//!
//! 边界与不变量：
//!   同一 reservationId/orderId/commandId 只能对应一个载荷；held 总量必须由活动条目重算；
//!   新命令不得回退 ledgerVersion 或 tick；所有失败在公开 journal 替换前返回，规范哈希覆盖全部持久字段。
//!
//! 已知风险：
//!   已嵌入 live canonical snapshot，但尚未接入 OrderV2 或 typed ABI；状态哈希字段顺序和领域标签
//!   变化会破坏旧快照兼容。`new_for_policy` 已冻结策略哈希，`new` 仍保留给严格恢复和兼容调用。
//!
//! 最近修改：2026-12-07 22:35:00 +08:00
//! SXB-RUST-FILE-HEADER:END
//! 账户级影子保证金容量预占账。
//!
//! 该账本只保存同一账户、保存代和风险策略下的保证金容量预占，不执行订单、不修改现金或账本。
//! 首次 `reserve` 要求风险快照与账本账户、策略、tick 和当前 held 总量同源，拒绝账本版本和 tick
//! 相对已观察条目回退，并按稳定命令身份幂等；
//! `settle` 只会把活动预占转为终态并减少影子容量，不消费订单成交或形成会计分录。所有变更都先
//! 构建并校验候选快照，失败时保留原 journal；规范状态哈希覆盖 schema、条目、累计 held 和命令身份。

use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt::{Display, Formatter};

use sxb_canonical::{CanonicalError, CanonicalWriter};
use sxb_types::{GenerationId, Money};

use crate::{StockRiskPolicyV1, StockRiskSnapshotV1};

/// 保证金容量账本快照的 schema 版本。
pub const MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION: u32 = 1;

/// 保证金容量账本规范编码版本。
pub const MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION: u32 = 1;

const STATE_HASH_DOMAIN: &str = "SXB_MARGIN_CAPACITY_JOURNAL_V1";

/// 保证金容量账本或其命令的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarginCapacityJournalErrorCode {
    /// 标识符为空、过长或不是可见 ASCII。
    InvalidIdentifier,
    /// 哈希不是 64 位小写十六进制 SHA-256。
    InvalidHash,
    /// 金额为零、为负或超出契约范围。
    InvalidAmount,
    /// tick 为负数或结算早于预占创建。
    InvalidTick,
    /// 版本为负或递增时溢出。
    InvalidVersion,
    /// 预占引用了 journal 已观察版本之前的账户账本版本。
    StaleLedgerVersion,
    /// 预占或结算引用了 journal 已观察 tick 之前的时钟。
    StaleTick,
    /// 条目状态、金额或命令字段互相矛盾。
    InvalidEntry,
    /// 多个条目复用了同一 reservationId。
    DuplicateReservationId,
    /// 多个条目复用了同一 orderId。
    DuplicateOrderId,
    /// 多个账户 journal 复用了同一账户身份。
    DuplicateAccount,
    /// 账户 journal 数量超过运行时容量上限。
    AccountLimitExceeded,
    /// 账户 journal 的保存代与 registry 不一致。
    GenerationMismatch,
    /// 同一命令身份被用于不同操作或不同载荷。
    CommandConflict,
    /// 风险快照不属于 journal 绑定账户。
    AccountMismatch,
    /// 风险快照策略与 journal 绑定策略不同。
    PolicyMismatch,
    /// 预占请求 tick 与风险快照 tick 不同。
    TickMismatch,
    /// 风险快照报告的预占容量与 journal held 总量不同。
    ReservedCapacityMismatch,
    /// 风险快照状态不允许新增风险。
    RiskNotOpenable,
    /// 可用保证金不足以覆盖新请求。
    InsufficientAvailableMargin,
    /// 指定的预占不存在。
    EntryNotFound,
    /// 指定预占已有终态，不能再由新命令结算。
    TerminalEntry,
    /// 消费金额大于原预占金额。
    InvalidConsumption,
    /// 快照 schema 或规范编码版本不受支持。
    UnsupportedSnapshotVersion,
    /// 快照累计 held 与条目重算结果不同。
    TotalHeldMismatch,
    /// 快照状态哈希与规范字段重算结果不同。
    StateHashMismatch,
    /// 受检长整型或金额算术溢出。
    Overflow,
    /// 已校验字段无法写入规范编码。
    CanonicalEncoding,
    /// canonical JSON 不是可解析且严格符合 schema 的对象。
    InvalidSnapshotJson,
    /// 可解析 JSON 与实现生成的 compact canonical JSON 不完全一致。
    NonCanonicalSnapshot,
    /// canonical JSON 超过允许的最大字节数。
    SnapshotTooLarge,
}

/// 保证金容量账本的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarginCapacityJournalError {
    code: MarginCapacityJournalErrorCode,
    field: &'static str,
}

impl MarginCapacityJournalError {
    pub(crate) const fn new(code: MarginCapacityJournalErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(self) -> MarginCapacityJournalErrorCode {
        self.code
    }

    /// 返回失败字段或公式名。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }

    const fn overflow(field: &'static str) -> Self {
        Self::new(MarginCapacityJournalErrorCode::Overflow, field)
    }

    const fn invalid_entry(field: &'static str) -> Self {
        Self::new(MarginCapacityJournalErrorCode::InvalidEntry, field)
    }
}

impl Display for MarginCapacityJournalError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(
            formatter,
            "{:?} failure at field or formula {}",
            self.code, self.field
        )
    }
}

impl Error for MarginCapacityJournalError {}

impl From<CanonicalError> for MarginCapacityJournalError {
    fn from(_: CanonicalError) -> Self {
        Self::new(
            MarginCapacityJournalErrorCode::CanonicalEncoding,
            "stateHash",
        )
    }
}

/// 单个保证金容量预占的生命周期状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarginCapacityEntryStatusV1 {
    /// 容量仍被占用。
    Held,
    /// 未消费任何容量并已全部释放。
    Released,
    /// 至少消费一部分容量，剩余部分已释放。
    Consumed,
}

impl MarginCapacityEntryStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Held => "HELD",
            Self::Released => "RELEASED",
            Self::Consumed => "CONSUMED",
        }
    }
}

/// 新预占命令的稳定结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarginCapacityReserveStatusV1 {
    /// 新预占已写入 journal。
    Reserved,
    /// 相同命令载荷已提交，返回原结果而未重复占用。
    Replayed,
}

/// 预占结算命令的稳定结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarginCapacitySettleStatusV1 {
    /// 预占未消费并已全部释放。
    Released,
    /// 预占已消费一部分或全部。
    Consumed,
    /// 相同命令载荷已提交，返回原结果而未再次修改 journal。
    Replayed,
}

/// 新保证金容量预占请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ReserveRequestV1 {
    reservation_id: String,
    order_id: String,
    instrument_id: String,
    amount: Money,
    account_ledger_version: i64,
    created_tick: i64,
    command_id: String,
}

impl ReserveRequestV1 {
    /// 创建并校验一个正金额预占请求。
    pub fn new(
        reservation_id: String,
        order_id: String,
        instrument_id: String,
        amount: Money,
        account_ledger_version: i64,
        created_tick: i64,
        command_id: String,
    ) -> Result<Self, MarginCapacityJournalError> {
        require_identifier(&reservation_id, "reservationId", 128)?;
        require_identifier(&order_id, "orderId", 128)?;
        require_identifier(&instrument_id, "instrumentId", 128)?;
        if amount.minor_units() <= 0 {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InvalidAmount,
                "amount",
            ));
        }
        require_non_negative_long(
            account_ledger_version,
            "accountLedgerVersion",
            MarginCapacityJournalErrorCode::InvalidVersion,
        )?;
        require_non_negative_long(
            created_tick,
            "createdTick",
            MarginCapacityJournalErrorCode::InvalidTick,
        )?;
        require_identifier(&command_id, "commandId", 256)?;
        Ok(Self {
            reservation_id,
            order_id,
            instrument_id,
            amount,
            account_ledger_version,
            created_tick,
            command_id,
        })
    }

    /// 返回预占身份。
    #[must_use]
    pub fn reservation_id(&self) -> &str {
        &self.reservation_id
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回预占金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 返回提交时的账户账本版本。
    #[must_use]
    pub const fn account_ledger_version(&self) -> i64 {
        self.account_ledger_version
    }

    /// 返回预占创建 tick。
    #[must_use]
    pub const fn created_tick(&self) -> i64 {
        self.created_tick
    }

    /// 返回稳定命令身份。
    #[must_use]
    pub fn command_id(&self) -> &str {
        &self.command_id
    }
}

/// 将一个活动预占转为终态的稳定命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SettleCommandV1 {
    reservation_id: String,
    consumed_amount: Money,
    settlement_tick: i64,
    command_id: String,
}

impl SettleCommandV1 {
    /// 创建并校验非负消费金额与结算 tick。
    pub fn new(
        reservation_id: String,
        consumed_amount: Money,
        settlement_tick: i64,
        command_id: String,
    ) -> Result<Self, MarginCapacityJournalError> {
        require_identifier(&reservation_id, "reservationId", 128)?;
        if consumed_amount.minor_units() < 0 {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InvalidAmount,
                "consumedAmount",
            ));
        }
        require_non_negative_long(
            settlement_tick,
            "settlementTick",
            MarginCapacityJournalErrorCode::InvalidTick,
        )?;
        require_identifier(&command_id, "commandId", 256)?;
        Ok(Self {
            reservation_id,
            consumed_amount,
            settlement_tick,
            command_id,
        })
    }

    /// 返回预占身份。
    #[must_use]
    pub fn reservation_id(&self) -> &str {
        &self.reservation_id
    }

    /// 返回从原预占中消费的金额。
    #[must_use]
    pub const fn consumed_amount(&self) -> Money {
        self.consumed_amount
    }

    /// 返回结算 tick。
    #[must_use]
    pub const fn settlement_tick(&self) -> i64 {
        self.settlement_tick
    }

    /// 返回稳定命令身份。
    #[must_use]
    pub fn command_id(&self) -> &str {
        &self.command_id
    }
}

/// 一个已提交的保证金容量预占条目。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarginCapacityEntryV1 {
    reservation_id: String,
    order_id: String,
    instrument_id: String,
    amount: Money,
    account_ledger_version: i64,
    created_tick: i64,
    status: MarginCapacityEntryStatusV1,
    consumed_amount: Money,
    released_amount: Money,
    settlement_tick: Option<i64>,
    version: i64,
    reserve_command_id: String,
    settle_command_id: Option<String>,
}

/// codec 解码出的未验证条目字段；最终必须交给 `from_snapshot` 统一校验。
#[derive(Clone, Debug)]
pub(crate) struct MarginCapacityEntryPartsV1 {
    pub(crate) reservation_id: String,
    pub(crate) order_id: String,
    pub(crate) instrument_id: String,
    pub(crate) amount: Money,
    pub(crate) account_ledger_version: i64,
    pub(crate) created_tick: i64,
    pub(crate) status: MarginCapacityEntryStatusV1,
    pub(crate) consumed_amount: Money,
    pub(crate) released_amount: Money,
    pub(crate) settlement_tick: Option<i64>,
    pub(crate) version: i64,
    pub(crate) reserve_command_id: String,
    pub(crate) settle_command_id: Option<String>,
}

impl MarginCapacityEntryPartsV1 {
    pub(crate) fn into_entry(self) -> MarginCapacityEntryV1 {
        MarginCapacityEntryV1 {
            reservation_id: self.reservation_id,
            order_id: self.order_id,
            instrument_id: self.instrument_id,
            amount: self.amount,
            account_ledger_version: self.account_ledger_version,
            created_tick: self.created_tick,
            status: self.status,
            consumed_amount: self.consumed_amount,
            released_amount: self.released_amount,
            settlement_tick: self.settlement_tick,
            version: self.version,
            reserve_command_id: self.reserve_command_id,
            settle_command_id: self.settle_command_id,
        }
    }
}

impl MarginCapacityEntryV1 {
    /// 返回预占身份。
    #[must_use]
    pub fn reservation_id(&self) -> &str {
        &self.reservation_id
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回原预占金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 返回提交时的账户账本版本。
    #[must_use]
    pub const fn account_ledger_version(&self) -> i64 {
        self.account_ledger_version
    }

    /// 返回预占创建 tick。
    #[must_use]
    pub const fn created_tick(&self) -> i64 {
        self.created_tick
    }

    /// 返回当前生命周期状态。
    #[must_use]
    pub const fn status(&self) -> MarginCapacityEntryStatusV1 {
        self.status
    }

    /// 返回已消费金额。
    #[must_use]
    pub const fn consumed_amount(&self) -> Money {
        self.consumed_amount
    }

    /// 返回已释放金额。
    ///
    /// Held 条目可用该字段记录已从影子容量释放、由实际持仓保证金接管的累计金额；
    /// 终态条目记录最终结算释放金额。
    #[must_use]
    pub const fn released_amount(&self) -> Money {
        self.released_amount
    }

    /// 终态条目返回结算 tick。
    #[must_use]
    pub const fn settlement_tick(&self) -> Option<i64> {
        self.settlement_tick
    }

    /// 返回条目版本；活动条目为零，结算后递增一次。
    #[must_use]
    pub const fn version(&self) -> i64 {
        self.version
    }

    /// 返回原预占命令身份。
    #[must_use]
    pub fn reserve_command_id(&self) -> &str {
        &self.reserve_command_id
    }

    /// 终态条目返回结算命令身份。
    #[must_use]
    pub fn settle_command_id(&self) -> Option<&str> {
        self.settle_command_id.as_deref()
    }

    /// 判断条目是否仍占用影子容量。
    #[must_use]
    pub const fn is_held(&self) -> bool {
        matches!(self.status, MarginCapacityEntryStatusV1::Held)
    }

    pub(crate) fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, MarginCapacityJournalError> {
        Ok(Self {
            reservation_id: self.reservation_id.clone(),
            order_id: self.order_id.clone(),
            instrument_id: map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            amount: self.amount,
            account_ledger_version: self.account_ledger_version,
            created_tick: self.created_tick,
            status: self.status,
            consumed_amount: self.consumed_amount,
            released_amount: self.released_amount,
            settlement_tick: self.settlement_tick,
            version: self.version,
            reserve_command_id: self.reserve_command_id.clone(),
            settle_command_id: self.settle_command_id.clone(),
        })
    }
}

/// 新预占命令的不可变返回结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarginCapacityReserveResultV1 {
    status: MarginCapacityReserveStatusV1,
    entry: MarginCapacityEntryV1,
    state_hash: String,
}

impl MarginCapacityReserveResultV1 {
    /// 返回新写入或幂等重放状态。
    #[must_use]
    pub const fn status(&self) -> MarginCapacityReserveStatusV1 {
        self.status
    }

    /// 返回命令对应的当前条目。
    #[must_use]
    pub const fn entry(&self) -> &MarginCapacityEntryV1 {
        &self.entry
    }

    /// 返回命令完成后的 journal 状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 预占结算命令的不可变返回结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarginCapacitySettleResultV1 {
    status: MarginCapacitySettleStatusV1,
    entry: MarginCapacityEntryV1,
    state_hash: String,
}

impl MarginCapacitySettleResultV1 {
    /// 返回释放、消费或幂等重放状态。
    #[must_use]
    pub const fn status(&self) -> MarginCapacitySettleStatusV1 {
        self.status
    }

    /// 返回结算后的终态条目。
    #[must_use]
    pub const fn entry(&self) -> &MarginCapacityEntryV1 {
        &self.entry
    }

    /// 返回命令完成后的 journal 状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 可持久化的保证金容量 journal 快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarginCapacitySnapshotV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    account_id: String,
    generation_id: GenerationId,
    risk_policy_id: String,
    risk_policy_hash: String,
    entries: Vec<MarginCapacityEntryV1>,
    total_held: Money,
    state_hash: String,
}

/// codec 解码出的未验证快照字段；不得绕过 journal 构造校验直接作为可信状态使用。
#[derive(Clone, Debug)]
pub(crate) struct MarginCapacitySnapshotPartsV1 {
    pub(crate) schema_version: u32,
    pub(crate) canonical_encoding_version: u32,
    pub(crate) account_id: String,
    pub(crate) generation_id: GenerationId,
    pub(crate) risk_policy_id: String,
    pub(crate) risk_policy_hash: String,
    pub(crate) entries: Vec<MarginCapacityEntryV1>,
    pub(crate) total_held: Money,
    pub(crate) state_hash: String,
}

impl MarginCapacitySnapshotPartsV1 {
    pub(crate) fn into_snapshot(self) -> MarginCapacitySnapshotV1 {
        MarginCapacitySnapshotV1 {
            schema_version: self.schema_version,
            canonical_encoding_version: self.canonical_encoding_version,
            account_id: self.account_id,
            generation_id: self.generation_id,
            risk_policy_id: self.risk_policy_id,
            risk_policy_hash: self.risk_policy_hash,
            entries: self.entries,
            total_held: self.total_held,
            state_hash: self.state_hash,
        }
    }
}

impl MarginCapacitySnapshotV1 {
    /// 返回快照 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回风险策略哈希。
    #[must_use]
    pub fn risk_policy_hash(&self) -> &str {
        &self.risk_policy_hash
    }

    /// 返回按 reservationId 排序的条目。
    #[must_use]
    pub fn entries(&self) -> &[MarginCapacityEntryV1] {
        &self.entries
    }

    /// 返回仍被占用的保证金容量。
    #[must_use]
    pub const fn total_held(&self) -> Money {
        self.total_held
    }

    /// 返回规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 账户级不可变命令绑定的影子保证金容量 journal。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarginCapacityJournalV1 {
    account_id: String,
    generation_id: GenerationId,
    risk_policy_id: String,
    risk_policy_hash: String,
    entries: Vec<MarginCapacityEntryV1>,
    total_held: Money,
    state_hash: String,
}

impl MarginCapacityJournalV1 {
    /// 创建空 journal，并绑定账户、保存代和风险策略身份。
    pub fn new(
        account_id: String,
        generation_id: GenerationId,
        risk_policy_id: String,
        risk_policy_hash: String,
    ) -> Result<Self, MarginCapacityJournalError> {
        Self::from_parts(
            account_id,
            generation_id,
            risk_policy_id,
            risk_policy_hash,
            Vec::new(),
        )
    }

    /// 从完整风险策略创建空 journal，并冻结规范策略哈希。
    pub fn new_for_policy(
        account_id: String,
        generation_id: GenerationId,
        policy: &StockRiskPolicyV1,
    ) -> Result<Self, MarginCapacityJournalError> {
        Self::new(
            account_id,
            generation_id,
            policy.policy_id().to_owned(),
            policy.policy_hash().to_owned(),
        )
    }

    /// 从快照排序、重算并验证 held 总量和规范状态哈希后重建 journal。
    pub fn from_snapshot(
        snapshot: MarginCapacitySnapshotV1,
    ) -> Result<Self, MarginCapacityJournalError> {
        if snapshot.schema_version != MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION
            || snapshot.canonical_encoding_version
                != MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION
        {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::UnsupportedSnapshotVersion,
                "snapshot.version",
            ));
        }
        require_sha256(&snapshot.state_hash, "stateHash")?;
        let journal = Self::from_parts(
            snapshot.account_id,
            snapshot.generation_id,
            snapshot.risk_policy_id,
            snapshot.risk_policy_hash,
            snapshot.entries,
        )?;
        if journal.total_held != snapshot.total_held {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::TotalHeldMismatch,
                "snapshot.totalHeld",
            ));
        }
        if journal.state_hash != snapshot.state_hash {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::StateHashMismatch,
                "snapshot.stateHash",
            ));
        }
        Ok(journal)
    }

    /// 返回绑定账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回绑定保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回绑定风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回绑定风险策略哈希。
    #[must_use]
    pub fn risk_policy_hash(&self) -> &str {
        &self.risk_policy_hash
    }

    /// 返回当前 held 容量总量。
    #[must_use]
    pub const fn total_held(&self) -> Money {
        self.total_held
    }

    /// 按 reservationId 查询任意活动或终态条目。
    #[must_use]
    pub fn entry(&self, reservation_id: &str) -> Option<&MarginCapacityEntryV1> {
        self.entries
            .iter()
            .find(|entry| entry.reservation_id == reservation_id)
    }

    /// 返回按 reservationId 稳定排序的全部条目。
    #[must_use]
    pub fn entries(&self) -> &[MarginCapacityEntryV1] {
        &self.entries
    }

    /// 返回当前规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 按公司目录股票主键映射重建保证金容量 journal，并重算 held 总量与规范哈希。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, MarginCapacityJournalError> {
        let mut entries = Vec::with_capacity(self.entries.len());
        for entry in &self.entries {
            entries.push(entry.rekey_company_catalog(instrument_ids)?);
        }
        Self::from_parts(
            self.account_id.clone(),
            self.generation_id,
            self.risk_policy_id.clone(),
            self.risk_policy_hash.clone(),
            entries,
        )
    }

    /// 返回不可变的完整持久化快照。
    #[must_use]
    pub fn snapshot(&self) -> MarginCapacitySnapshotV1 {
        MarginCapacitySnapshotV1 {
            schema_version: MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION,
            canonical_encoding_version: MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION,
            account_id: self.account_id.clone(),
            generation_id: self.generation_id,
            risk_policy_id: self.risk_policy_id.clone(),
            risk_policy_hash: self.risk_policy_hash.clone(),
            entries: self.entries.clone(),
            total_held: self.total_held,
            state_hash: self.state_hash.clone(),
        }
    }

    /// 在风险快照同源且容量充足时提交一个新预占。
    ///
    /// 相同 commandId 和完全相同请求载荷返回 [`MarginCapacityReserveStatusV1::Replayed`]，
    /// 不再次占用容量。新命令必须通过账户、策略、tick、ledgerVersion、held 总量、风险可开仓和
    /// 可用保证金检查，且 tick 与 ledgerVersion 不得回退到 journal 已观察值之前。
    pub fn reserve(
        &mut self,
        request: &ReserveRequestV1,
        snapshot: &StockRiskSnapshotV1,
    ) -> Result<MarginCapacityReserveResultV1, MarginCapacityJournalError> {
        if let Some(result) = self.reserve_replay(request)? {
            return Ok(result);
        }
        self.require_snapshot_binding(snapshot)?;
        if self
            .entries
            .iter()
            .any(|entry| entry.reservation_id == request.reservation_id)
        {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::DuplicateReservationId,
                "reservationId",
            ));
        }
        if self
            .entries
            .iter()
            .any(|entry| entry.order_id == request.order_id)
        {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::DuplicateOrderId,
                "orderId",
            ));
        }
        if request.created_tick != snapshot.as_of_tick() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::TickMismatch,
                "createdTick",
            ));
        }
        if request.account_ledger_version < self.latest_account_ledger_version() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::StaleLedgerVersion,
                "accountLedgerVersion",
            ));
        }
        if request.created_tick < self.latest_observed_tick() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::StaleTick,
                "createdTick",
            ));
        }
        if snapshot.reserved_margin_capacity() != self.total_held {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::ReservedCapacityMismatch,
                "snapshot.reservedMarginCapacity",
            ));
        }
        if !snapshot.can_open_risk() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::RiskNotOpenable,
                "snapshot.status",
            ));
        }
        if snapshot.available_margin().minor_units() < request.amount.minor_units() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InsufficientAvailableMargin,
                "snapshot.availableMargin",
            ));
        }
        let total_held = self
            .total_held
            .checked_add(request.amount)
            .map_err(|_| MarginCapacityJournalError::overflow("totalHeld"))?;
        let entry = MarginCapacityEntryV1 {
            reservation_id: request.reservation_id.clone(),
            order_id: request.order_id.clone(),
            instrument_id: request.instrument_id.clone(),
            amount: request.amount,
            account_ledger_version: request.account_ledger_version,
            created_tick: request.created_tick,
            status: MarginCapacityEntryStatusV1::Held,
            consumed_amount: Money::zero(),
            released_amount: Money::zero(),
            settlement_tick: None,
            version: 0,
            reserve_command_id: request.command_id.clone(),
            settle_command_id: None,
        };
        let mut entries = self.entries.clone();
        entries.push(entry.clone());
        let candidate = Self::from_parts(
            self.account_id.clone(),
            self.generation_id,
            self.risk_policy_id.clone(),
            self.risk_policy_hash.clone(),
            entries,
        )?;
        if candidate.total_held != total_held {
            return Err(MarginCapacityJournalError::invalid_entry("totalHeld"));
        }
        *self = candidate;
        Ok(MarginCapacityReserveResultV1 {
            status: MarginCapacityReserveStatusV1::Reserved,
            entry,
            state_hash: self.state_hash.clone(),
        })
    }

    /// 查询一个 reserve 命令是否已有精确持久化结果。
    ///
    /// 精确载荷返回 `Replayed`；同一命令 ID 被 settle 或其他 reserve 载荷占用时返回稳定冲突；
    /// 未知命令返回 `None`。该查询不要求当前风险快照，因为重放只返回已经提交的持久化证据。
    pub fn reserve_replay(
        &self,
        request: &ReserveRequestV1,
    ) -> Result<Option<MarginCapacityReserveResultV1>, MarginCapacityJournalError> {
        match self.find_command(request.command_id()) {
            Some(CommandOwner::Reserve(index))
                if reserve_payload_matches(&self.entries[index], request) =>
            {
                Ok(Some(self.reserve_replay_result(&self.entries[index])))
            }
            Some(CommandOwner::Reserve(_) | CommandOwner::Settle(_)) => {
                Err(MarginCapacityJournalError::new(
                    MarginCapacityJournalErrorCode::CommandConflict,
                    "commandId",
                ))
            }
            None => Ok(None),
        }
    }

    /// 将一个活动预占完整地转为释放或消费终态。
    ///
    /// 不论消费比例如何，只移除该条目原预占的整个金额；`consumedAmount` 与剩余释放额写入条目。
    /// 相同 commandId 和相同载荷在终态后仍返回 Replayed，其他终态命令返回稳定冲突。新结算命令
    /// 的 tick 不得早于 journal 已观察 tick。
    pub fn settle(
        &mut self,
        command: &SettleCommandV1,
    ) -> Result<MarginCapacitySettleResultV1, MarginCapacityJournalError> {
        if let Some(owner) = self.find_command(command.command_id()) {
            return match owner {
                CommandOwner::Settle(index)
                    if settle_payload_matches(&self.entries[index], command) =>
                {
                    Ok(self.settle_replay_result(&self.entries[index]))
                }
                CommandOwner::Reserve(_) | CommandOwner::Settle(_) => {
                    Err(MarginCapacityJournalError::new(
                        MarginCapacityJournalErrorCode::CommandConflict,
                        "commandId",
                    ))
                }
            };
        }
        let index = self
            .entries
            .iter()
            .position(|entry| entry.reservation_id == command.reservation_id)
            .ok_or_else(|| {
                MarginCapacityJournalError::new(
                    MarginCapacityJournalErrorCode::EntryNotFound,
                    "reservationId",
                )
            })?;
        let current = &self.entries[index];
        if current.status != MarginCapacityEntryStatusV1::Held {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::TerminalEntry,
                "reservationId",
            ));
        }
        if command.settlement_tick < self.latest_observed_tick() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::StaleTick,
                "settlementTick",
            ));
        }
        if command.consumed_amount.minor_units() > current.amount.minor_units() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InvalidConsumption,
                "consumedAmount",
            ));
        }
        let next_version = current
            .version
            .checked_add(1)
            .ok_or_else(|| MarginCapacityJournalError::overflow("entry.version"))?;
        let effective_held = current
            .amount
            .checked_sub(current.released_amount)
            .map_err(|_| MarginCapacityJournalError::invalid_entry("totalHeld"))?;
        let released_minor_units = current
            .amount
            .minor_units()
            .checked_sub(command.consumed_amount.minor_units())
            .ok_or_else(|| MarginCapacityJournalError::overflow("releasedAmount"))?;
        let status = if command.consumed_amount.minor_units() == 0 {
            MarginCapacityEntryStatusV1::Released
        } else {
            MarginCapacityEntryStatusV1::Consumed
        };
        let settled = MarginCapacityEntryV1 {
            reservation_id: current.reservation_id.clone(),
            order_id: current.order_id.clone(),
            instrument_id: current.instrument_id.clone(),
            amount: current.amount,
            account_ledger_version: current.account_ledger_version,
            created_tick: current.created_tick,
            status,
            consumed_amount: command.consumed_amount,
            released_amount: Money::from_minor_units(released_minor_units),
            settlement_tick: Some(command.settlement_tick),
            version: next_version,
            reserve_command_id: current.reserve_command_id.clone(),
            settle_command_id: Some(command.command_id.clone()),
        };
        let total_held = self
            .total_held
            .checked_sub(effective_held)
            .map_err(|_| MarginCapacityJournalError::invalid_entry("totalHeld"))?;
        let mut entries = self.entries.clone();
        entries[index] = settled.clone();
        let candidate = Self::from_parts(
            self.account_id.clone(),
            self.generation_id,
            self.risk_policy_id.clone(),
            self.risk_policy_hash.clone(),
            entries,
        )?;
        if candidate.total_held != total_held {
            return Err(MarginCapacityJournalError::invalid_entry("totalHeld"));
        }
        *self = candidate;
        let status = if settled.status == MarginCapacityEntryStatusV1::Released {
            MarginCapacitySettleStatusV1::Released
        } else {
            MarginCapacitySettleStatusV1::Consumed
        };
        Ok(MarginCapacitySettleResultV1 {
            status,
            entry: settled,
            state_hash: self.state_hash.clone(),
        })
    }

    /// 将 Held 条目的累计已释放容量推进到目标金额。
    ///
    /// 自动分批通过该操作把已成交部分的影子容量让渡给实际持仓保证金，同时保持
    /// 条目的原始 `amount` 与 Held 生命周期不变，保证最终结算、重放和快照恢复仍
    /// 只执行一次并可在旧档上兼容读取。
    pub fn release_held_capacity(
        &mut self,
        reservation_id: &str,
        cumulative_released: Money,
    ) -> Result<MarginCapacityEntryV1, MarginCapacityJournalError> {
        if cumulative_released.is_negative() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InvalidAmount,
                "releasedAmount",
            ));
        }
        let index = self
            .entries
            .iter()
            .position(|entry| entry.reservation_id == reservation_id)
            .ok_or_else(|| {
                MarginCapacityJournalError::new(
                    MarginCapacityJournalErrorCode::EntryNotFound,
                    "reservationId",
                )
            })?;
        let current = &self.entries[index];
        if !current.is_held() {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::TerminalEntry,
                "reservationId",
            ));
        }
        if cumulative_released < current.released_amount {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InvalidAmount,
                "releasedAmount",
            ));
        }
        if cumulative_released == current.released_amount {
            return Ok(current.clone());
        }
        if cumulative_released >= current.amount {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::InvalidAmount,
                "releasedAmount",
            ));
        }
        let updated = MarginCapacityEntryV1 {
            released_amount: cumulative_released,
            ..current.clone()
        };
        let mut entries = self.entries.clone();
        entries[index] = updated.clone();
        let candidate = Self::from_parts(
            self.account_id.clone(),
            self.generation_id,
            self.risk_policy_id.clone(),
            self.risk_policy_hash.clone(),
            entries,
        )?;
        *self = candidate;
        Ok(updated)
    }

    fn from_parts(
        account_id: String,
        generation_id: GenerationId,
        risk_policy_id: String,
        risk_policy_hash: String,
        entries: Vec<MarginCapacityEntryV1>,
    ) -> Result<Self, MarginCapacityJournalError> {
        require_identifier(&account_id, "accountId", 64)?;
        require_identifier(&risk_policy_id, "riskPolicyId", 96)?;
        require_sha256(&risk_policy_hash, "riskPolicyHash")?;
        let (entries, total_held) = normalize_entries(entries)?;
        let state_hash = compute_state_hash(
            &account_id,
            generation_id,
            &risk_policy_id,
            &risk_policy_hash,
            &entries,
            total_held,
        )?;
        Ok(Self {
            account_id,
            generation_id,
            risk_policy_id,
            risk_policy_hash,
            entries,
            total_held,
            state_hash,
        })
    }

    fn latest_observed_tick(&self) -> i64 {
        self.entries.iter().fold(0_i64, |latest, entry| {
            let entry_tick = entry.settlement_tick.unwrap_or(entry.created_tick);
            latest.max(entry_tick)
        })
    }

    fn latest_account_ledger_version(&self) -> i64 {
        self.entries
            .iter()
            .map(|entry| entry.account_ledger_version)
            .max()
            .unwrap_or(0)
    }

    fn require_snapshot_binding(
        &self,
        snapshot: &StockRiskSnapshotV1,
    ) -> Result<(), MarginCapacityJournalError> {
        if snapshot.account_id() != self.account_id {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::AccountMismatch,
                "snapshot.accountId",
            ));
        }
        if snapshot.policy().policy_id() != self.risk_policy_id
            || snapshot.policy().policy_hash() != self.risk_policy_hash
        {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::PolicyMismatch,
                "snapshot.policy",
            ));
        }
        Ok(())
    }

    fn find_command(&self, command_id: &str) -> Option<CommandOwner> {
        for (index, entry) in self.entries.iter().enumerate() {
            if entry.reserve_command_id == command_id {
                return Some(CommandOwner::Reserve(index));
            }
            if entry.settle_command_id.as_deref() == Some(command_id) {
                return Some(CommandOwner::Settle(index));
            }
        }
        None
    }

    fn reserve_replay_result(
        &self,
        entry: &MarginCapacityEntryV1,
    ) -> MarginCapacityReserveResultV1 {
        MarginCapacityReserveResultV1 {
            status: MarginCapacityReserveStatusV1::Replayed,
            entry: entry.clone(),
            state_hash: self.state_hash.clone(),
        }
    }

    fn settle_replay_result(&self, entry: &MarginCapacityEntryV1) -> MarginCapacitySettleResultV1 {
        MarginCapacitySettleResultV1 {
            status: MarginCapacitySettleStatusV1::Replayed,
            entry: entry.clone(),
            state_hash: self.state_hash.clone(),
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum CommandOwner {
    Reserve(usize),
    Settle(usize),
}

fn normalize_entries(
    mut entries: Vec<MarginCapacityEntryV1>,
) -> Result<(Vec<MarginCapacityEntryV1>, Money), MarginCapacityJournalError> {
    entries.sort_by(|left, right| left.reservation_id.cmp(&right.reservation_id));
    let mut reservation_ids = BTreeSet::new();
    let mut order_ids = BTreeSet::new();
    let mut command_ids = BTreeSet::new();
    let mut total_held = Money::zero();
    for entry in &entries {
        validate_entry(entry)?;
        if !reservation_ids.insert(entry.reservation_id.as_str()) {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::DuplicateReservationId,
                "reservationId",
            ));
        }
        if !order_ids.insert(entry.order_id.as_str()) {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::DuplicateOrderId,
                "orderId",
            ));
        }
        if !command_ids.insert(entry.reserve_command_id.as_str()) {
            return Err(MarginCapacityJournalError::new(
                MarginCapacityJournalErrorCode::CommandConflict,
                "reserveCommandId",
            ));
        }
        if let Some(command_id) = entry.settle_command_id.as_deref() {
            if !command_ids.insert(command_id) {
                return Err(MarginCapacityJournalError::new(
                    MarginCapacityJournalErrorCode::CommandConflict,
                    "settleCommandId",
                ));
            }
        }
        if entry.is_held() {
            let effective_held = entry
                .amount
                .checked_sub(entry.released_amount)
                .map_err(|_| MarginCapacityJournalError::invalid_entry("totalHeld"))?;
            total_held = total_held
                .checked_add(effective_held)
                .map_err(|_| MarginCapacityJournalError::overflow("totalHeld"))?;
        }
    }
    Ok((entries, total_held))
}

fn validate_entry(entry: &MarginCapacityEntryV1) -> Result<(), MarginCapacityJournalError> {
    require_identifier(&entry.reservation_id, "reservationId", 128)?;
    require_identifier(&entry.order_id, "orderId", 128)?;
    require_identifier(&entry.instrument_id, "instrumentId", 128)?;
    if entry.amount.minor_units() <= 0 {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::InvalidAmount,
            "entry.amount",
        ));
    }
    require_non_negative_long(
        entry.account_ledger_version,
        "entry.accountLedgerVersion",
        MarginCapacityJournalErrorCode::InvalidVersion,
    )?;
    require_non_negative_long(
        entry.created_tick,
        "entry.createdTick",
        MarginCapacityJournalErrorCode::InvalidTick,
    )?;
    require_non_negative_long(
        entry.version,
        "entry.version",
        MarginCapacityJournalErrorCode::InvalidVersion,
    )?;
    require_identifier(&entry.reserve_command_id, "reserveCommandId", 256)?;
    if let Some(command_id) = entry.settle_command_id.as_deref() {
        require_identifier(command_id, "settleCommandId", 256)?;
    }
    if entry.consumed_amount.minor_units() < 0 || entry.released_amount.minor_units() < 0 {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::InvalidAmount,
            "entry.amounts",
        ));
    }
    match entry.status {
        MarginCapacityEntryStatusV1::Held => {
            if entry.version != 0
                || entry.consumed_amount != Money::zero()
                || entry.released_amount >= entry.amount
                || entry.settlement_tick.is_some()
                || entry.settle_command_id.is_some()
            {
                return Err(MarginCapacityJournalError::invalid_entry("entry.heldState"));
            }
        }
        MarginCapacityEntryStatusV1::Released => {
            let settlement_tick = entry
                .settlement_tick
                .ok_or_else(|| MarginCapacityJournalError::invalid_entry("entry.settlementTick"))?;
            if entry.version != 1
                || entry.consumed_amount != Money::zero()
                || entry.released_amount != entry.amount
                || entry.settle_command_id.is_none()
                || settlement_tick < entry.created_tick
            {
                return Err(MarginCapacityJournalError::invalid_entry(
                    "entry.releasedState",
                ));
            }
        }
        MarginCapacityEntryStatusV1::Consumed => {
            let settlement_tick = entry
                .settlement_tick
                .ok_or_else(|| MarginCapacityJournalError::invalid_entry("entry.settlementTick"))?;
            let expected_released = entry
                .amount
                .minor_units()
                .checked_sub(entry.consumed_amount.minor_units())
                .ok_or_else(|| {
                    MarginCapacityJournalError::new(
                        MarginCapacityJournalErrorCode::InvalidConsumption,
                        "entry.consumedAmount",
                    )
                })?;
            if entry.version != 1
                || entry.consumed_amount.minor_units() <= 0
                || expected_released < 0
                || entry.released_amount.minor_units() != expected_released
                || entry.settle_command_id.is_none()
                || settlement_tick < entry.created_tick
            {
                return Err(MarginCapacityJournalError::invalid_entry(
                    "entry.consumedState",
                ));
            }
        }
    }
    Ok(())
}

fn reserve_payload_matches(entry: &MarginCapacityEntryV1, request: &ReserveRequestV1) -> bool {
    entry.reservation_id == request.reservation_id
        && entry.order_id == request.order_id
        && entry.instrument_id == request.instrument_id
        && entry.amount == request.amount
        && entry.account_ledger_version == request.account_ledger_version
        && entry.created_tick == request.created_tick
}

fn settle_payload_matches(entry: &MarginCapacityEntryV1, command: &SettleCommandV1) -> bool {
    entry.reservation_id == command.reservation_id
        && entry.consumed_amount == command.consumed_amount
        && entry.settlement_tick == Some(command.settlement_tick)
}

fn compute_state_hash(
    account_id: &str,
    generation_id: GenerationId,
    risk_policy_id: &str,
    risk_policy_hash: &str,
    entries: &[MarginCapacityEntryV1],
    total_held: Money,
) -> Result<String, MarginCapacityJournalError> {
    let entry_count = u32::try_from(entries.len())
        .map_err(|_| MarginCapacityJournalError::overflow("entries.length"))?;
    let mut writer = CanonicalWriter::new(STATE_HASH_DOMAIN)?;
    writer.unsigned_int("schemaVersion", MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION)?;
    writer.unsigned_int(
        "canonicalEncodingVersion",
        MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION,
    )?;
    write_text(&mut writer, "accountId", account_id)?;
    write_text(&mut writer, "generationId", &generation_id.to_string())?;
    write_text(&mut writer, "riskPolicyId", risk_policy_id)?;
    writer.hash_reference("riskPolicyHash", risk_policy_hash)?;
    writer.signed_long("totalHeldMinorUnits", total_held.minor_units())?;
    writer.unsigned_int("entryCount", entry_count)?;
    for entry in entries {
        write_text(&mut writer, "reservationId", &entry.reservation_id)?;
        write_text(&mut writer, "orderId", &entry.order_id)?;
        write_text(&mut writer, "instrumentId", &entry.instrument_id)?;
        writer.signed_long("amountMinorUnits", entry.amount.minor_units())?;
        writer.signed_long("accountLedgerVersion", entry.account_ledger_version)?;
        writer.signed_long("createdTick", entry.created_tick)?;
        write_text(&mut writer, "status", entry.status.persisted_name())?;
        writer.signed_long(
            "consumedAmountMinorUnits",
            entry.consumed_amount.minor_units(),
        )?;
        writer.signed_long(
            "releasedAmountMinorUnits",
            entry.released_amount.minor_units(),
        )?;
        writer.optional_signed_long("settlementTick", entry.settlement_tick)?;
        writer.signed_long("version", entry.version)?;
        write_text(&mut writer, "reserveCommandId", &entry.reserve_command_id)?;
        writer.optional_text("settleCommandId", entry.settle_command_id.as_deref())?;
    }
    Ok(writer.finish_hex())
}

fn write_text(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: &str,
) -> Result<(), MarginCapacityJournalError> {
    writer.text(tag)?;
    writer.text(value)?;
    Ok(())
}

fn require_identifier(
    value: &str,
    field: &'static str,
    maximum_length: usize,
) -> Result<(), MarginCapacityJournalError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::InvalidIdentifier,
            field,
        ));
    }
    Ok(())
}

fn map_stock_instrument_id(
    legacy: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> Result<String, MarginCapacityJournalError> {
    if !legacy.starts_with("equity:") && !legacy.starts_with("eq.") {
        return Ok(legacy.to_owned());
    }
    instrument_ids.get(legacy).cloned().ok_or_else(|| {
        MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::InvalidIdentifier,
            "instrumentId",
        )
    })
}

fn require_sha256(value: &str, field: &'static str) -> Result<(), MarginCapacityJournalError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(MarginCapacityJournalError::new(
            MarginCapacityJournalErrorCode::InvalidHash,
            field,
        ));
    }
    Ok(())
}

fn require_non_negative_long(
    value: i64,
    field: &'static str,
    code: MarginCapacityJournalErrorCode,
) -> Result<(), MarginCapacityJournalError> {
    if value < 0 {
        return Err(MarginCapacityJournalError::new(code, field));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{
        MarginCapacityJournalErrorCode, MarginCapacityJournalV1,
        MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION,
    };
    use sxb_types::{GenerationId, Money};

    #[test]
    fn snapshot_validation_rejects_version_total_and_hash_tampering(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let journal = MarginCapacityJournalV1::new(
            "acct-margin".to_owned(),
            GenerationId::parse("0000000042")?,
            "stock-risk-retail-2x-v1".to_owned(),
            "a".repeat(64),
        )?;
        let valid = journal.snapshot();

        let mut unsupported = valid.clone();
        unsupported.schema_version = MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION + 1;
        let version_error = MarginCapacityJournalV1::from_snapshot(unsupported)
            .err()
            .ok_or("unsupported snapshot version was accepted")?;
        assert_eq!(
            version_error.code(),
            MarginCapacityJournalErrorCode::UnsupportedSnapshotVersion
        );

        let mut total_mismatch = valid.clone();
        total_mismatch.total_held = Money::from_minor_units(1);
        let total_error = MarginCapacityJournalV1::from_snapshot(total_mismatch)
            .err()
            .ok_or("tampered total held was accepted")?;
        assert_eq!(
            total_error.code(),
            MarginCapacityJournalErrorCode::TotalHeldMismatch
        );

        let mut hash_mismatch = valid;
        hash_mismatch.state_hash = "0".repeat(64);
        let hash_error = MarginCapacityJournalV1::from_snapshot(hash_mismatch)
            .err()
            .ok_or("tampered state hash was accepted")?;
        assert_eq!(
            hash_error.code(),
            MarginCapacityJournalErrorCode::StateHashMismatch
        );
        Ok(())
    }
}
