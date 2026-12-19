//! 钱包 saga 账本的不可变投影、确定排序、领域分离哈希和规范 JSON 编解码器。
//!
//! 快照只接受有界意向集合，按稳定身份排序，并以精确 journal 正文计算外层哈希。解码重建全部
//! 值和状态迁移证据；未知、重复、越界、非规范或哈希不一致的数据必须失败。
//!
//! 本模块不读取实时钱包、不执行钱包调用、不提交账本、不写文件，也不自动重试。
//! 钱包副作用和跨系统状态编排由外层编排负责。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use crate::{ApplicationError, ApplicationErrorCode};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_ledger::LedgerErrorCode;
use sxb_types::Money;

const MAX_INTENTS: usize = 256;
const HASH_DOMAIN: &str = "SXB_WALLET_SAGA_JOURNAL_V1";
const SCHEMA: &str = "sector_bourse.wallet_saga_journal.v1";

/// 显式 wallet-saga 模式。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletSagaMode {
    /// 把现金从外部钱包转入交易所。
    Deposit,
    /// 把现金从交易所转出到外部钱包。
    Withdraw,
    /// 借方外部 wallet 到 repay 债务然后 loans。
    RepayLiabilities,
}

impl WalletSagaMode {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Deposit => "DEPOSIT",
            Self::Withdraw => "WITHDRAW",
            Self::RepayLiabilities => "REPAY_LIABILITIES",
        }
    }
}

/// 持久生命周期状态的一个 wallet saga。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum SagaState {
    /// 意图是持久之前任意 wallet 副作用。
    Prepared,
    /// Withdrawal 账本借方是已提交之前 wallet 信用点。
    WithdrawalDebited,
    /// 已观察到精确钱包资金变动。
    WalletApplied,
    /// Deposit 交易是已提交。
    DepositCommitted,
    /// Withdrawal 交易是已提交。
    WithdrawalCommitted,
    /// 负债 reposting 是已提交。
    RepaymentCommitted,
    /// 完整请求的 transfer 已完成。
    Completed,
    /// wallet 已应用 less 比请求的。
    PartiallyApplied,
    /// 无 wallet 副作用保持。
    FailedNoSideEffect,
    /// 恢复锁阻止后续写入。
    RecoveryRequired,
}

impl SagaState {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Prepared => "PREPARED",
            Self::WithdrawalDebited => "WITHDRAWAL_DEBITED",
            Self::WalletApplied => "WALLET_APPLIED",
            Self::DepositCommitted => "DEPOSIT_COMMITTED",
            Self::WithdrawalCommitted => "WITHDRAWAL_COMMITTED",
            Self::RepaymentCommitted => "REPAYMENT_COMMITTED",
            Self::Completed => "COMPLETED",
            Self::PartiallyApplied => "PARTIALLY_APPLIED",
            Self::FailedNoSideEffect => "FAILED_NO_SIDE_EFFECT",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
        }
    }

    fn is_pre_application(self) -> bool {
        matches!(
            self,
            Self::Prepared | Self::WithdrawalDebited | Self::FailedNoSideEffect
        )
    }

    fn requires_observation(self) -> bool {
        matches!(
            self,
            Self::WalletApplied
                | Self::DepositCommitted
                | Self::WithdrawalCommitted
                | Self::RepaymentCommitted
                | Self::Completed
                | Self::PartiallyApplied
        )
    }
}

/// 不可变已观察 external-wallet 快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletSnapshot {
    account_id: String,
    balance: Money,
}

impl WalletSnapshot {
    /// 创建一个非负 wallet 快照。
    pub fn new(account_id: String, balance: Money) -> Result<Self, ApplicationError> {
        if balance.is_negative() {
            return Err(failure("Wallet balance must be non-negative"));
        }
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            balance,
        })
    }

    /// 返回外部 wallet 账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回精确 wallet balance。
    #[must_use]
    pub const fn balance(&self) -> Money {
        self.balance
    }
}

/// 不可变持久 wallet-saga 意图。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletIntent {
    wallet_intent_id: String,
    account_id: String,
    repayment_intent_id: Option<String>,
    requested_wallet_debit: Money,
    expected_wallet_delta: Money,
    expected_deposit: Money,
    observed_delta: Option<Money>,
    action_id: String,
    deposit_transaction_id: String,
    repayment_transaction_id: String,
    loan_repayment_transaction_id: String,
    compensation_id: String,
    pre_wallet_snapshot: WalletSnapshot,
    post_wallet_snapshot: WalletSnapshot,
    ledger_tick: u64,
    mode: WalletSagaMode,
    unfunded_mandatory_obligation: Money,
    state: SagaState,
    ledger_rejection_code: Option<LedgerErrorCode>,
    recovery_diagnostic_code: Option<String>,
}

impl WalletIntent {
    /// Reconstructs 且校验一个持久化意图从其冻结证据。
    #[allow(clippy::too_many_arguments)]
    fn from_parts(
        wallet_intent_id: String,
        account_id: String,
        repayment_intent_id: Option<String>,
        requested_wallet_debit: Money,
        expected_deposit: Money,
        observed_delta: Option<Money>,
        pre_wallet_snapshot: WalletSnapshot,
        ledger_tick: u64,
        mode: WalletSagaMode,
        unfunded_mandatory_obligation: Money,
        state: SagaState,
        ledger_rejection_code: Option<LedgerErrorCode>,
        recovery_diagnostic_code: Option<String>,
    ) -> Result<Self, ApplicationError> {
        let wallet_intent_id = require_identifier(wallet_intent_id, "walletIntentId", 64)?;
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let repayment_intent_id = repayment_intent_id
            .map(|value| require_identifier(value, "repaymentIntentId", 64))
            .transpose()?;
        if requested_wallet_debit.minor_units() <= 0 {
            return Err(failure("requestedWalletDebit must be strictly positive"));
        }
        if expected_deposit.minor_units() <= 0
            || expected_deposit.minor_units() > requested_wallet_debit.minor_units()
        {
            return Err(failure(
                "Expected transfer must be positive and not exceed request",
            ));
        }
        if pre_wallet_snapshot.account_id != account_id {
            return Err(failure(
                "Wallet snapshots must belong to the intent account",
            ));
        }
        if ledger_tick > i64::MAX as u64 {
            return Err(failure("ledgerTick exceeds signed 64-bit range"));
        }
        if unfunded_mandatory_obligation.is_negative() {
            return Err(failure("unfundedMandatoryObligation must be non-negative"));
        }
        if mode == WalletSagaMode::RepayLiabilities && repayment_intent_id.is_none() {
            return Err(failure("Repayment intent requires repaymentIntentId"));
        }
        let expected_wallet_delta = match mode {
            WalletSagaMode::Withdraw => expected_deposit,
            WalletSagaMode::Deposit | WalletSagaMode::RepayLiabilities => {
                let raw = expected_deposit
                    .minor_units()
                    .checked_neg()
                    .ok_or_else(|| failure("expected wallet delta overflow"))?;
                Money::from_minor_units(raw)
            }
        };
        let post_balance = match mode {
            WalletSagaMode::Withdraw => {
                pre_wallet_snapshot
                    .balance
                    .checked_add(expected_deposit)
                    .map_err(|error| failure(format!("wallet balance addition failed: {error}")))?
            }
            WalletSagaMode::Deposit | WalletSagaMode::RepayLiabilities => pre_wallet_snapshot
                .balance
                .checked_sub(expected_deposit)
                .map_err(|error| failure(format!("wallet balance subtraction failed: {error}")))?,
        };
        let post_wallet_snapshot = WalletSnapshot::new(account_id.clone(), post_balance)?;
        if observed_delta.is_some_and(|value| value != expected_deposit) {
            return Err(failure(
                "Observed delta must exactly match expected deposit",
            ));
        }
        let recovery_diagnostic_code = recovery_diagnostic_code
            .map(|value| require_identifier(value, "recoveryDiagnosticCode", 96))
            .transpose()?;
        if state == SagaState::RecoveryRequired && recovery_diagnostic_code.is_none() {
            return Err(failure("Recovery states require a diagnostic code"));
        }
        if state != SagaState::RecoveryRequired
            && (ledger_rejection_code.is_some() || recovery_diagnostic_code.is_some())
        {
            return Err(failure(
                "Recovery evidence is only valid in RECOVERY_REQUIRED",
            ));
        }
        if state.is_pre_application() && observed_delta.is_some() {
            return Err(failure(
                "Pre-application states cannot contain observed evidence",
            ));
        }
        if state.requires_observation() && observed_delta.is_none() {
            return Err(failure("Post-application states require observed evidence"));
        }
        Ok(Self {
            action_id: format!("sxb-wallet-{wallet_intent_id}"),
            deposit_transaction_id: format!(
                "{}{wallet_intent_id}",
                if mode == WalletSagaMode::Withdraw {
                    "sxb-withdraw-"
                } else {
                    "sxb-deposit-"
                }
            ),
            repayment_transaction_id: format!("sxb-debt-{wallet_intent_id}"),
            loan_repayment_transaction_id: format!("sxb-loan-{wallet_intent_id}"),
            compensation_id: format!("sxb-comp-{wallet_intent_id}"),
            wallet_intent_id,
            account_id,
            repayment_intent_id,
            requested_wallet_debit,
            expected_wallet_delta,
            expected_deposit,
            observed_delta,
            pre_wallet_snapshot,
            post_wallet_snapshot,
            ledger_tick,
            mode,
            unfunded_mandatory_obligation,
            state,
            ledger_rejection_code,
            recovery_diagnostic_code,
        })
    }

    /// 返回 wallet 意图身份。
    #[must_use]
    pub fn wallet_intent_id(&self) -> &str {
        &self.wallet_intent_id
    }
    /// 返回外部 wallet 账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }
    /// 返回可选偿还身份。
    #[must_use]
    pub fn repayment_intent_id(&self) -> Option<&str> {
        self.repayment_intent_id.as_deref()
    }
    /// 返回请求的 wallet 借方。
    #[must_use]
    pub const fn requested_wallet_debit(&self) -> Money {
        self.requested_wallet_debit
    }
    /// 返回有符号的预期钱包资金变动。
    #[must_use]
    pub const fn expected_wallet_delta(&self) -> Money {
        self.expected_wallet_delta
    }
    /// 返回正预期 transfer。
    #[must_use]
    pub const fn expected_deposit(&self) -> Money {
        self.expected_deposit
    }
    /// 返回可选已观察 transfer。
    #[must_use]
    pub const fn observed_delta(&self) -> Option<Money> {
        self.observed_delta
    }
    /// 返回确定性 wallet action id。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }
    /// 返回 deposit 交易 id。
    #[must_use]
    pub fn deposit_transaction_id(&self) -> &str {
        &self.deposit_transaction_id
    }
    /// 返回债务偿还交易 id。
    #[must_use]
    pub fn repayment_transaction_id(&self) -> &str {
        &self.repayment_transaction_id
    }
    /// 返回借款偿还交易 id。
    #[must_use]
    pub fn loan_repayment_transaction_id(&self) -> &str {
        &self.loan_repayment_transaction_id
    }
    /// 返回 compensation id。
    #[must_use]
    pub fn compensation_id(&self) -> &str {
        &self.compensation_id
    }
    /// 返回钱包操作前的快照。
    #[must_use]
    pub const fn pre_wallet_snapshot(&self) -> &WalletSnapshot {
        &self.pre_wallet_snapshot
    }
    /// 返回预期提交后的钱包快照。
    #[must_use]
    pub const fn post_wallet_snapshot(&self) -> &WalletSnapshot {
        &self.post_wallet_snapshot
    }
    /// 返回账本 tick。
    #[must_use]
    pub const fn ledger_tick(&self) -> u64 {
        self.ledger_tick
    }
    /// 返回 wallet saga 模式。
    #[must_use]
    pub const fn mode(&self) -> WalletSagaMode {
        self.mode
    }
    /// 返回 uncovered mandatory 金额。
    #[must_use]
    pub const fn unfunded_mandatory_obligation(&self) -> Money {
        self.unfunded_mandatory_obligation
    }
    /// 返回当前状态。
    #[must_use]
    pub const fn state(&self) -> SagaState {
        self.state
    }
    /// 返回可选账本拒绝。
    #[must_use]
    pub const fn ledger_rejection_code(&self) -> Option<LedgerErrorCode> {
        self.ledger_rejection_code
    }
    /// 返回可选恢复诊断。
    #[must_use]
    pub fn recovery_diagnostic_code(&self) -> Option<&str> {
        self.recovery_diagnostic_code.as_deref()
    }
}

/// 不可变规范 wallet-saga journal 快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WalletSagaJournalSnapshotV1 {
    intents: Vec<WalletIntent>,
    snapshot_hash: String,
}

impl WalletSagaJournalSnapshotV1 {
    /// 创建一个 deduplicated 快照已排序由 wallet 意图 id。
    pub fn new(intents: Vec<WalletIntent>) -> Result<Self, ApplicationError> {
        if intents.len() > MAX_INTENTS {
            return Err(failure("wallet journal has too many intents"));
        }
        let mut sorted = BTreeMap::new();
        for intent in intents {
            if sorted
                .insert(intent.wallet_intent_id.clone(), intent)
                .is_some()
            {
                return Err(failure("duplicate wallet intent identity"));
            }
        }
        let mut snapshot = Self {
            intents: sorted.into_values().collect(),
            snapshot_hash: String::new(),
        };
        snapshot.snapshot_hash = snapshot.compute_hash()?;
        Ok(snapshot)
    }

    /// 按规范顺序返回意向。
    #[must_use]
    pub fn intents(&self) -> &[WalletIntent] {
        &self.intents
    }
    /// 返回 domain-separated wallet 快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }

    fn compute_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = writer(HASH_DOMAIN)?;
        text(&mut writer, &self.intents.len().to_string())?;
        for intent in &self.intents {
            for value in [
                intent.wallet_intent_id.as_str(),
                intent.account_id.as_str(),
                intent.repayment_intent_id.as_deref().unwrap_or("<none>"),
                &intent.requested_wallet_debit.minor_units().to_string(),
                &intent.expected_wallet_delta.minor_units().to_string(),
                &intent.expected_deposit.minor_units().to_string(),
                &intent.observed_delta.map_or_else(
                    || "<none>".to_owned(),
                    |value| value.minor_units().to_string(),
                ),
                intent.action_id.as_str(),
                intent.deposit_transaction_id.as_str(),
                intent.repayment_transaction_id.as_str(),
                intent.loan_repayment_transaction_id.as_str(),
                intent.compensation_id.as_str(),
                intent.pre_wallet_snapshot.account_id.as_str(),
                &intent.pre_wallet_snapshot.balance.minor_units().to_string(),
                intent.post_wallet_snapshot.account_id.as_str(),
                &intent
                    .post_wallet_snapshot
                    .balance
                    .minor_units()
                    .to_string(),
                &intent.ledger_tick.to_string(),
                intent.mode.persisted_name(),
                &intent
                    .unfunded_mandatory_obligation
                    .minor_units()
                    .to_string(),
                intent.state.persisted_name(),
                intent
                    .ledger_rejection_code
                    .map_or("<none>", ledger_error_name),
                intent
                    .recovery_diagnostic_code
                    .as_deref()
                    .unwrap_or("<none>"),
            ] {
                text(&mut writer, value)?;
            }
        }
        Ok(writer.finish_hex())
    }
}

/// 编码一个精确规范 wallet-saga journal。
pub fn encode_wallet_journal(
    snapshot: &WalletSagaJournalSnapshotV1,
) -> Result<String, ApplicationError> {
    let body = serde_json::to_string(&WalletJournalBodyDto::from(snapshot))
        .map_err(|error| failure(format!("wallet journal JSON encoding failed: {error}")))?;
    let body_hash = format!("sha256:{}", sha256_hex(body.as_bytes()));
    if body
        .len()
        .saturating_add(body_hash.len())
        .saturating_add(32)
        > 16 * 1024 * 1024
    {
        return Err(failure("wallet journal exceeds the character limit"));
    }
    Ok(format!(
        "{},\"snapshot_hash\":\"{}\"}}",
        body.strip_suffix('}')
            .ok_or_else(|| failure("wallet journal body is not an object"))?,
        body_hash
    ))
}

/// 解码且验证一个精确规范 wallet-saga journal。
pub fn decode_wallet_journal(
    source: &str,
) -> Result<WalletSagaJournalSnapshotV1, ApplicationError> {
    let document: WalletJournalDto = serde_json::from_str(source)
        .map_err(|error| failure(format!("wallet journal JSON decoding failed: {error}")))?;
    if document.schema != SCHEMA {
        return Err(failure("wallet journal schema mismatch"));
    }
    if document.intents.len() > MAX_INTENTS {
        return Err(failure("wallet journal has too many intents"));
    }
    let intents = document
        .intents
        .iter()
        .map(intent_from_dto)
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = WalletSagaJournalSnapshotV1::new(intents)?;
    let body = serde_json::to_string(&WalletJournalBodyDto::from(&snapshot))
        .map_err(|error| failure(format!("wallet journal JSON encoding failed: {error}")))?;
    if document.snapshot_hash != format!("sha256:{}", sha256_hex(body.as_bytes()))
        || encode_wallet_journal(&snapshot)? != source
    {
        return Err(failure(
            "wallet journal snapshot hash or canonical JSON mismatch",
        ));
    }
    Ok(snapshot)
}

#[derive(Serialize)]
struct WalletJournalBodyDto {
    schema: String,
    intents: Vec<WalletIntentDto>,
}

impl From<&WalletSagaJournalSnapshotV1> for WalletJournalBodyDto {
    fn from(value: &WalletSagaJournalSnapshotV1) -> Self {
        Self {
            schema: SCHEMA.to_owned(),
            intents: value.intents.iter().map(WalletIntentDto::from).collect(),
        }
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct WalletJournalDto {
    schema: String,
    intents: Vec<WalletIntentDto>,
    snapshot_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct WalletIntentDto {
    wallet_intent_id: String,
    account_id: String,
    repayment_intent_id: Option<String>,
    requested_wallet_debit_minor_units: i64,
    expected_wallet_delta_minor_units: i64,
    expected_deposit_minor_units: i64,
    observed_delta_minor_units: Option<i64>,
    action_id: String,
    deposit_transaction_id: String,
    repayment_transaction_id: String,
    loan_repayment_transaction_id: String,
    compensation_id: String,
    pre_wallet_snapshot: WalletSnapshotDto,
    post_wallet_snapshot: WalletSnapshotDto,
    ledger_tick: u64,
    mode: String,
    unfunded_mandatory_obligation_minor_units: i64,
    state: String,
    ledger_rejection_code: Option<String>,
    recovery_diagnostic_code: Option<String>,
}

impl From<&WalletIntent> for WalletIntentDto {
    fn from(value: &WalletIntent) -> Self {
        Self {
            wallet_intent_id: value.wallet_intent_id.clone(),
            account_id: value.account_id.clone(),
            repayment_intent_id: value.repayment_intent_id.clone(),
            requested_wallet_debit_minor_units: value.requested_wallet_debit.minor_units(),
            expected_wallet_delta_minor_units: value.expected_wallet_delta.minor_units(),
            expected_deposit_minor_units: value.expected_deposit.minor_units(),
            observed_delta_minor_units: value.observed_delta.map(Money::minor_units),
            action_id: value.action_id.clone(),
            deposit_transaction_id: value.deposit_transaction_id.clone(),
            repayment_transaction_id: value.repayment_transaction_id.clone(),
            loan_repayment_transaction_id: value.loan_repayment_transaction_id.clone(),
            compensation_id: value.compensation_id.clone(),
            pre_wallet_snapshot: WalletSnapshotDto::from(&value.pre_wallet_snapshot),
            post_wallet_snapshot: WalletSnapshotDto::from(&value.post_wallet_snapshot),
            ledger_tick: value.ledger_tick,
            mode: value.mode.persisted_name().to_owned(),
            unfunded_mandatory_obligation_minor_units: value
                .unfunded_mandatory_obligation
                .minor_units(),
            state: value.state.persisted_name().to_owned(),
            ledger_rejection_code: value
                .ledger_rejection_code
                .map(ledger_error_name)
                .map(str::to_owned),
            recovery_diagnostic_code: value.recovery_diagnostic_code.clone(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct WalletSnapshotDto {
    account_id: String,
    balance_minor_units: i64,
}

impl From<&WalletSnapshot> for WalletSnapshotDto {
    fn from(value: &WalletSnapshot) -> Self {
        Self {
            account_id: value.account_id.clone(),
            balance_minor_units: value.balance.minor_units(),
        }
    }
}

fn intent_from_dto(value: &WalletIntentDto) -> Result<WalletIntent, ApplicationError> {
    let mode = match value.mode.as_str() {
        "DEPOSIT" => WalletSagaMode::Deposit,
        "WITHDRAW" => WalletSagaMode::Withdraw,
        "REPAY_LIABILITIES" => WalletSagaMode::RepayLiabilities,
        _ => return Err(failure("wallet saga mode is invalid")),
    };
    let state = parse_state(&value.state)?;
    let pre = WalletSnapshot::new(
        value.pre_wallet_snapshot.account_id.clone(),
        Money::from_minor_units(value.pre_wallet_snapshot.balance_minor_units),
    )?;
    let post = WalletSnapshot::new(
        value.post_wallet_snapshot.account_id.clone(),
        Money::from_minor_units(value.post_wallet_snapshot.balance_minor_units),
    )?;
    let observed = value
        .observed_delta_minor_units
        .map(Money::from_minor_units);
    let rejection = value
        .ledger_rejection_code
        .as_deref()
        .map(parse_ledger_error)
        .transpose()?;
    let intent = WalletIntent::from_parts(
        value.wallet_intent_id.clone(),
        value.account_id.clone(),
        value.repayment_intent_id.clone(),
        Money::from_minor_units(value.requested_wallet_debit_minor_units),
        Money::from_minor_units(value.expected_deposit_minor_units),
        observed,
        pre,
        value.ledger_tick,
        mode,
        Money::from_minor_units(value.unfunded_mandatory_obligation_minor_units),
        state,
        rejection,
        value.recovery_diagnostic_code.clone(),
    )?;
    if value.expected_wallet_delta_minor_units != intent.expected_wallet_delta.minor_units()
        || value.expected_deposit_minor_units != intent.expected_deposit.minor_units()
        || value.action_id != intent.action_id
        || value.deposit_transaction_id != intent.deposit_transaction_id
        || value.repayment_transaction_id != intent.repayment_transaction_id
        || value.loan_repayment_transaction_id != intent.loan_repayment_transaction_id
        || value.compensation_id != intent.compensation_id
        || post != intent.post_wallet_snapshot
    {
        return Err(failure("wallet intent boundary or identity mismatch"));
    }
    Ok(intent)
}

fn parse_state(value: &str) -> Result<SagaState, ApplicationError> {
    match value {
        "PREPARED" => Ok(SagaState::Prepared),
        "WITHDRAWAL_DEBITED" => Ok(SagaState::WithdrawalDebited),
        "WALLET_APPLIED" => Ok(SagaState::WalletApplied),
        "DEPOSIT_COMMITTED" => Ok(SagaState::DepositCommitted),
        "WITHDRAWAL_COMMITTED" => Ok(SagaState::WithdrawalCommitted),
        "REPAYMENT_COMMITTED" => Ok(SagaState::RepaymentCommitted),
        "COMPLETED" => Ok(SagaState::Completed),
        "PARTIALLY_APPLIED" => Ok(SagaState::PartiallyApplied),
        "FAILED_NO_SIDE_EFFECT" => Ok(SagaState::FailedNoSideEffect),
        "RECOVERY_REQUIRED" => Ok(SagaState::RecoveryRequired),
        _ => Err(failure("wallet saga state is invalid")),
    }
}

fn writer(domain: &str) -> Result<CanonicalWriter, ApplicationError> {
    CanonicalWriter::new(domain)
        .map_err(|error| failure(format!("wallet journal canonical encoding failed: {error}")))
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ApplicationError> {
    writer
        .text(value)
        .map_err(|error| failure(format!("wallet journal canonical encoding failed: {error}")))
}

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut result = String::with_capacity(64);
    for value in digest {
        result.push(char::from_digit(u32::from(value >> 4), 16).unwrap_or('0'));
        result.push(char::from_digit(u32::from(value & 0x0f), 16).unwrap_or('0'));
    }
    result
}

fn ledger_error_name(value: LedgerErrorCode) -> &'static str {
    match value {
        LedgerErrorCode::InvalidTransactionStatus => "INVALID_TRANSACTION_STATUS",
        LedgerErrorCode::TransactionIdConflict => "TRANSACTION_ID_CONFLICT",
        LedgerErrorCode::IdempotencyKeyConflict => "IDEMPOTENCY_KEY_CONFLICT",
        LedgerErrorCode::NonMonotonicTick => "NON_MONOTONIC_TICK",
        LedgerErrorCode::UnbalancedTransaction => "UNBALANCED_TRANSACTION",
        LedgerErrorCode::InvalidPosting => "INVALID_POSTING",
        LedgerErrorCode::DuplicatePosting => "DUPLICATE_POSTING",
        LedgerErrorCode::CashControlPostingForbidden => "CASH_CONTROL_POSTING_FORBIDDEN",
        LedgerErrorCode::InvalidAuditFence => "INVALID_AUDIT_FENCE",
        LedgerErrorCode::NegativeCashSubaccount => "NEGATIVE_CASH_SUBACCOUNT",
        LedgerErrorCode::AccountingOverflow => "ACCOUNTING_OVERFLOW",
        LedgerErrorCode::StagingGenerationMismatch => "STAGING_GENERATION_MISMATCH",
        LedgerErrorCode::StagingVersionMismatch => "STAGING_VERSION_MISMATCH",
        LedgerErrorCode::StagingStale => "STAGING_STALE",
        LedgerErrorCode::StagingDiscarded => "STAGING_DISCARDED",
        LedgerErrorCode::AtomicPublicationRejected => "ATOMIC_PUBLICATION_REJECTED",
        LedgerErrorCode::AtomicRecoveryRequired => "ATOMIC_RECOVERY_REQUIRED",
        LedgerErrorCode::AtomicReentrantOperation => "ATOMIC_REENTRANT_OPERATION",
        LedgerErrorCode::NullStagingToken => "NULL_STAGING_TOKEN",
        LedgerErrorCode::UnknownStagingToken => "UNKNOWN_STAGING_TOKEN",
    }
}

fn parse_ledger_error(value: &str) -> Result<LedgerErrorCode, ApplicationError> {
    match value {
        "INVALID_TRANSACTION_STATUS" => Ok(LedgerErrorCode::InvalidTransactionStatus),
        "TRANSACTION_ID_CONFLICT" => Ok(LedgerErrorCode::TransactionIdConflict),
        "IDEMPOTENCY_KEY_CONFLICT" => Ok(LedgerErrorCode::IdempotencyKeyConflict),
        "NON_MONOTONIC_TICK" => Ok(LedgerErrorCode::NonMonotonicTick),
        "UNBALANCED_TRANSACTION" => Ok(LedgerErrorCode::UnbalancedTransaction),
        "INVALID_POSTING" => Ok(LedgerErrorCode::InvalidPosting),
        "DUPLICATE_POSTING" => Ok(LedgerErrorCode::DuplicatePosting),
        "CASH_CONTROL_POSTING_FORBIDDEN" => Ok(LedgerErrorCode::CashControlPostingForbidden),
        "INVALID_AUDIT_FENCE" => Ok(LedgerErrorCode::InvalidAuditFence),
        "NEGATIVE_CASH_SUBACCOUNT" => Ok(LedgerErrorCode::NegativeCashSubaccount),
        "ACCOUNTING_OVERFLOW" => Ok(LedgerErrorCode::AccountingOverflow),
        "STAGING_GENERATION_MISMATCH" => Ok(LedgerErrorCode::StagingGenerationMismatch),
        "STAGING_VERSION_MISMATCH" => Ok(LedgerErrorCode::StagingVersionMismatch),
        "STAGING_STALE" => Ok(LedgerErrorCode::StagingStale),
        "STAGING_DISCARDED" => Ok(LedgerErrorCode::StagingDiscarded),
        "ATOMIC_PUBLICATION_REJECTED" => Ok(LedgerErrorCode::AtomicPublicationRejected),
        "ATOMIC_RECOVERY_REQUIRED" => Ok(LedgerErrorCode::AtomicRecoveryRequired),
        "ATOMIC_REENTRANT_OPERATION" => Ok(LedgerErrorCode::AtomicReentrantOperation),
        "NULL_STAGING_TOKEN" => Ok(LedgerErrorCode::NullStagingToken),
        "UNKNOWN_STAGING_TOKEN" => Ok(LedgerErrorCode::UnknownStagingToken),
        _ => Err(failure("ledger rejection code is invalid")),
    }
}

fn require_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, ApplicationError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be visible ASCII without spaces"
        )));
    }
    Ok(value)
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}
