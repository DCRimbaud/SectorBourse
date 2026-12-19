//! Live 现金股票运行时的 NPC 终止结算执行组件。
//!
//! 职责：
//!   在已提交账户、持仓和订单快照上执行一次全量多头退市结算，生成平衡的终止账本交易、
//!   更新后的持仓快照和可重放回执。该模块只处理纯现金股票终止，不决定公司生命周期，
//!   不发布 StateStore，也不访问游戏、UI 或 JNI。
//!
//! 边界与不变量：
//!   调用方必须以同一 owner-thread 运行时传入快照；generation、游戏日和 tick 必须与命令一致。
//!   标的不得存在活动订单，持仓必须为正多头。账本和持仓先在私有候选上完成全部校验，
//!   只有两边都成功后才一起替换运行时状态。失败不得留下半提交。
//!
//! 已知风险：
//!   该组件目前要求一次结算该标的全部多头，尚未覆盖按日流动性预算拆分；公司状态和终止报价
//!   内容仍由外层终止服务验证。ABI8 已统一审计身份与 Rust ledger 围栏；玩家按钮仍
//!   必须等待 termination store/company lifecycle 的 authority-receipt 发布接线后才能启用。
//!
//! 最近修改：2026-12-19。

use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_ledger::{
    AccountCode, AtomicTransactionRequest, InMemoryStagedLedger, LedgerError,
    LedgerPartitionVersion, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_math::{checked_multiply, mul_div_ceiling, mul_div_half_away};
use sxb_orders::{InMemoryOrderOwner, PositionLotV1};
use sxb_positions::{InMemoryPositionLotStore, RuntimePositionSnapshotV1};
use sxb_settlement::TerminationSettlementCommandV1;
use sxb_types::{
    GenerationId, Money, Price, Quantity, RateBps, RatePpm, RATE_BPS_RATIO_DENOMINATOR,
    RATE_PPM_UNIT_DENOMINATOR,
};

use crate::{CompanyCatalogRustRekeyV1, LiveRuntimeError, LiveRuntimeErrorCode};

const TERMINATION_CASHFLOW_VERSION: u32 = 1;
const TERMINATION_TERMS_HASH_DOMAIN: &str = "LIVE_TERMINATION_CASH_SETTLEMENT_TERMS_V1";
const TERMINATION_RECEIPT_HASH_DOMAIN: &str = "LIVE_TERMINATION_SETTLEMENT_RECEIPT_V1";
const TERMINATION_RECEIPT_EVENT_PREFIX: &str = "term-receipt-";
const ABI6_LEGACY_TERMINATION_EVENT_PREFIX: &str = "term-event-";
pub(crate) const MAX_TERMINATION_RECEIPTS: usize = 4_096;

/// 一次 NPC 现金终止结算的不可变经济条款。
///
/// 冻结市场命令负责公司、事件引用、计划、报价、generation 与市场证据栅栏；该值只补充从
/// 已认证计划中解析出的执行价格、费用和显式折价。任何条款变化都会生成不同账本身份。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveTerminationSettlementCommandV1 {
    settlement: TerminationSettlementCommandV1,
    reference_price: Price,
    fee_rate: RatePpm,
    fixed_fee: Money,
    explicit_haircut: RateBps,
    audit_batch_identity_hash: Option<String>,
}

impl LiveTerminationSettlementCommandV1 {
    /// 创建一条完整、不可变的终止结算命令。
    ///
    /// # 错误
    ///
    /// 费用率为负、固定费用或终止折价为负时拒绝。
    pub fn new(
        settlement: TerminationSettlementCommandV1,
        reference_price: Price,
        fee_rate: RatePpm,
        fixed_fee: Money,
        explicit_haircut: RateBps,
    ) -> Result<Self, LiveRuntimeError> {
        Self::new_with_optional_audit_batch_identity_hash(
            settlement,
            reference_price,
            fee_rate,
            fixed_fee,
            explicit_haircut,
            None,
        )
    }

    /// 创建绑定终止批次审计身份的终止结算命令。
    ///
    /// audit identity 由终止计划和价格记录共同派生为小写 SHA-256。Rust 使用它作为
    /// ledger 终止围栏、交易 ID 和 source event 的稳定后缀；terms hash 仍独立用于幂等冲突检测。
    pub fn new_with_audit_batch_identity_hash(
        settlement: TerminationSettlementCommandV1,
        reference_price: Price,
        fee_rate: RatePpm,
        fixed_fee: Money,
        explicit_haircut: RateBps,
        audit_batch_identity_hash: String,
    ) -> Result<Self, LiveRuntimeError> {
        if !is_lower_hex_64(&audit_batch_identity_hash) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "termination audit batch identity must be lower-case SHA-256",
            ));
        }
        Self::new_with_optional_audit_batch_identity_hash(
            settlement,
            reference_price,
            fee_rate,
            fixed_fee,
            explicit_haircut,
            Some(audit_batch_identity_hash),
        )
    }

    fn new_with_optional_audit_batch_identity_hash(
        settlement: TerminationSettlementCommandV1,
        reference_price: Price,
        fee_rate: RatePpm,
        fixed_fee: Money,
        explicit_haircut: RateBps,
        audit_batch_identity_hash: Option<String>,
    ) -> Result<Self, LiveRuntimeError> {
        if fee_rate.ppm() < 0 || fixed_fee.is_negative() || explicit_haircut.minor_units() < 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "termination fees and haircut must be non-negative",
            ));
        }
        Ok(Self {
            settlement,
            reference_price,
            fee_rate,
            fixed_fee,
            explicit_haircut,
            audit_batch_identity_hash,
        })
    }

    /// 返回显式 audit batch identity；ABI7 legacy crate 默认没有覆盖值。
    #[must_use]
    pub fn explicit_audit_batch_identity_hash(&self) -> Option<&str> {
        self.audit_batch_identity_hash.as_deref()
    }

    /// 按公司目录映射重建冻结终止命令；公司、股票、计划和报价引用必须全部有明确目标。
    pub(crate) fn rekey_company_catalog(
        &self,
        rekey: &CompanyCatalogRustRekeyV1,
    ) -> Result<Self, LiveRuntimeError> {
        let settlement = self.settlement();
        let mapped_settlement = TerminationSettlementCommandV1::new(
            settlement.idempotency_key().to_owned(),
            settlement.account_id().to_owned(),
            rekey.company_id(settlement.company_id())?,
            rekey.rekey_instrument_id(settlement.instrument_id())?,
            rekey.termination_plan_id(settlement.plan_id())?,
            rekey.termination_quote_id(settlement.quote_id())?,
            rekey.termination_quote_hash(settlement.quote_hash())?,
            rekey.termination_company_state_hash(settlement.expected_company_state_hash())?,
            rekey.termination_market_evidence_hash(settlement.expected_market_evidence_hash())?,
            settlement.expected_generation_id(),
            settlement.settlement_game_day(),
            settlement.state_generation(),
        )
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("termination settlement command rekey failed: {error}"),
            )
        })?;
        match self.explicit_audit_batch_identity_hash() {
            Some(legacy_audit) => Self::new_with_audit_batch_identity_hash(
                mapped_settlement,
                self.reference_price(),
                self.fee_rate(),
                self.fixed_fee(),
                self.explicit_haircut(),
                rekey.termination_batch_identity_hash(legacy_audit)?,
            ),
            None => Self::new(
                mapped_settlement,
                self.reference_price(),
                self.fee_rate(),
                self.fixed_fee(),
                self.explicit_haircut(),
            ),
        }
    }

    /// 返回实际用于 ledger 围栏的 audit batch identity。
    pub fn audit_batch_identity_hash(&self) -> Result<String, LiveRuntimeError> {
        match &self.audit_batch_identity_hash {
            Some(value) => Ok(value.clone()),
            None => compute_legacy_terms_hash(self),
        }
    }

    /// 返回冻结的终止结算身份和栅栏。
    #[must_use]
    pub const fn settlement(&self) -> &TerminationSettlementCommandV1 {
        &self.settlement
    }

    /// 返回已认证终止参考价。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回按百万分率表示的终止费用率。
    #[must_use]
    pub const fn fee_rate(&self) -> RatePpm {
        self.fee_rate
    }

    /// 返回固定终止费用。
    #[must_use]
    pub const fn fixed_fee(&self) -> Money {
        self.fixed_fee
    }

    /// 返回显式终止折价。
    #[must_use]
    pub const fn explicit_haircut(&self) -> RateBps {
        self.explicit_haircut
    }
}

/// 已提交终止结算的稳定持久化记录。
///
/// 该记录保存完整命令身份、经济条款、账本交易和终止前后持仓证据。它不替代账本或持仓
/// owner，而是作为重放和审计的唯一历史证据。缺失该记录时不得根据当前持仓反推历史。
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct LiveTerminationSettlementRecordV1 {
    command: LiveTerminationSettlementCommandV1,
    terms_hash: String,
    transaction_id: String,
    ledger_transaction_json: String,
    settled_quantity: Quantity,
    gross_notional: Money,
    explicit_haircut: Money,
    gross_cashflow: Money,
    carrying_amount: Money,
    termination_fee: Money,
    net_cashflow: Money,
    cash_increase: Money,
    cash_decrease: Money,
    loan_increase: Money,
    debt_increase: Money,
    realized_pnl: Money,
    before_position_version: u64,
    before_position_hash: String,
    after_position_version: u64,
    after_position_hash: String,
}

impl LiveTerminationSettlementRecordV1 {
    /// 重新构造一条已提交记录并校验所有可重算身份。
    ///
    /// 解码入口必须经过该构造函数，不能直接信任存档中的哈希、金额或版本字段。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        command: LiveTerminationSettlementCommandV1,
        terms_hash: String,
        transaction_id: String,
        ledger_transaction_json: String,
        settled_quantity: Quantity,
        gross_notional: Money,
        explicit_haircut: Money,
        gross_cashflow: Money,
        carrying_amount: Money,
        termination_fee: Money,
        net_cashflow: Money,
        cash_increase: Money,
        cash_decrease: Money,
        debt_increase: Money,
        realized_pnl: Money,
        before_position_version: u64,
        before_position_hash: String,
        after_position_version: u64,
        after_position_hash: String,
    ) -> Result<Self, LiveRuntimeError> {
        if settled_quantity.units() <= 0 {
            return Err(record_failure(
                "termination record quantity must be strictly positive",
            ));
        }
        let expected_terms_hash = compute_terms_hash(&command)?;
        if terms_hash != expected_terms_hash {
            return Err(record_failure(
                "termination record terms hash does not re-derive",
            ));
        }
        let audit_batch_identity_hash = command.audit_batch_identity_hash()?;
        let expected_transaction_id = format!("term-tx-{audit_batch_identity_hash}");
        if transaction_id != expected_transaction_id {
            return Err(record_failure(
                "termination record transaction identity does not derive from audit batch",
            ));
        }
        let transaction =
            sxb_ledger::decode_transaction_json(&ledger_transaction_json).map_err(|error| {
                record_failure(format!(
                    "termination record ledger transaction is invalid: {error}"
                ))
            })?;
        if transaction.transaction_id() != transaction_id
            || transaction.account_id() != command.settlement().account_id()
            || transaction.idempotency_key() != command.settlement().idempotency_key()
            || transaction.kind() != LedgerTransactionKind::TerminationSettlement
            || transaction.status() != LedgerStatus::Committed
            || transaction.source_event_id()
                != Some(
                    format!("{TERMINATION_RECEIPT_EVENT_PREFIX}{audit_batch_identity_hash}")
                        .as_str(),
                )
            || transaction.source_business_key()
                != Some(
                    format!(
                        "sector_bourse.termination-batch/{audit_batch_identity_hash}/v{TERMINATION_CASHFLOW_VERSION}"
                    )
                    .as_str(),
                )
            || transaction.termination_batch_identity_hash()
                != Some(audit_batch_identity_hash.as_str())
            || transaction.settlement_cashflow_version() != Some(TERMINATION_CASHFLOW_VERSION)
        {
            return Err(record_failure(
                "termination record ledger transaction identity is inconsistent",
            ));
        }
        if before_position_version == 0
            || after_position_version
                != before_position_version
                    .checked_add(1)
                    .ok_or_else(|| record_failure("termination position version overflow"))?
        {
            return Err(record_failure(
                "termination record position range is not exactly one committed version",
            ));
        }
        if !is_lower_hex_64(&before_position_hash) || !is_lower_hex_64(&after_position_hash) {
            return Err(record_failure(
                "termination record position hashes must be lower-case SHA-256",
            ));
        }
        let reconstructed = receipt_values_from_transaction(&command, &transaction)?;
        if reconstructed.settled_quantity != settled_quantity
            || reconstructed.gross_notional != gross_notional
            || reconstructed.explicit_haircut != explicit_haircut
            || reconstructed.gross_cashflow != gross_cashflow
            || reconstructed.carrying_amount != carrying_amount
            || reconstructed.termination_fee != termination_fee
            || reconstructed.net_cashflow != net_cashflow
            || reconstructed.cash_increase != cash_increase
            || reconstructed.cash_decrease != cash_decrease
            || reconstructed.debt_increase != debt_increase
            || reconstructed.realized_pnl != realized_pnl
        {
            return Err(record_failure(
                "termination record economics do not match its ledger transaction",
            ));
        }
        Ok(Self {
            command,
            terms_hash,
            transaction_id,
            ledger_transaction_json,
            settled_quantity,
            gross_notional,
            explicit_haircut,
            gross_cashflow,
            carrying_amount,
            termination_fee,
            net_cashflow,
            cash_increase,
            cash_decrease,
            loan_increase: reconstructed.loan_increase,
            debt_increase,
            realized_pnl,
            before_position_version,
            before_position_hash,
            after_position_version,
            after_position_hash,
        })
    }

    /// 校验本记录与当前账本中的同一已提交交易逐字段一致。
    pub(crate) fn require_ledger_transaction(
        &self,
        transaction: &LedgerTransaction,
    ) -> Result<(), LiveRuntimeError> {
        let encoded = sxb_ledger::encode_transaction_json(transaction).map_err(|error| {
            record_failure(format!(
                "termination ledger transaction re-encoding failed: {error}"
            ))
        })?;
        if transaction
            != &sxb_ledger::decode_transaction_json(&self.ledger_transaction_json).map_err(
                |error| {
                    record_failure(format!(
                        "termination record transaction decoding failed: {error}"
                    ))
                },
            )?
            || encoded != self.ledger_transaction_json
        {
            return Err(record_failure(
                "termination record differs from the committed ledger transaction",
            ));
        }
        Ok(())
    }

    /// 判断记录是否精确对应同一冻结命令和经济条款。
    pub(crate) fn matches_command(
        &self,
        command: &LiveTerminationSettlementCommandV1,
    ) -> Result<bool, LiveRuntimeError> {
        Ok(&self.command == command && self.terms_hash == compute_terms_hash(command)?)
    }

    pub(crate) const fn command(&self) -> &LiveTerminationSettlementCommandV1 {
        &self.command
    }

    pub(crate) fn terms_hash(&self) -> &str {
        &self.terms_hash
    }

    pub(crate) fn explicit_audit_batch_identity_hash(&self) -> Option<&str> {
        self.command.explicit_audit_batch_identity_hash()
    }

    pub(crate) fn audit_batch_identity_hash(&self) -> Result<String, LiveRuntimeError> {
        self.command.audit_batch_identity_hash()
    }

    pub(crate) fn read_receipt(&self) -> LiveTerminationSettlementReceiptV1 {
        LiveTerminationSettlementReceiptV1 {
            record: self.clone(),
            replayed: false,
        }
    }

    /// 返回终止账本交易身份。
    pub(crate) fn transaction_id(&self) -> &str {
        &self.transaction_id
    }

    /// 返回终止账本交易的精确 canonical JSON。
    pub(crate) fn ledger_transaction_json(&self) -> &str {
        &self.ledger_transaction_json
    }

    /// 返回已结算多头数量。
    pub(crate) const fn settled_quantity(&self) -> Quantity {
        self.settled_quantity
    }

    /// 返回已认证参考价。
    pub(crate) const fn reference_price(&self) -> Price {
        self.command.reference_price()
    }

    /// 返回未扣折价和费用前的名义金额。
    pub(crate) const fn gross_notional(&self) -> Money {
        self.gross_notional
    }

    /// 返回显式终止折价。
    pub(crate) const fn explicit_haircut(&self) -> Money {
        self.explicit_haircut
    }

    /// 返回扣除显式折价后的金额。
    pub(crate) const fn gross_cashflow(&self) -> Money {
        self.gross_cashflow
    }

    /// 返回已结算持仓成本。
    pub(crate) const fn carrying_amount(&self) -> Money {
        self.carrying_amount
    }

    /// 返回终止费用。
    pub(crate) const fn termination_fee(&self) -> Money {
        self.termination_fee
    }

    /// 返回费用后的有符号净现金流。
    pub(crate) const fn net_cashflow(&self) -> Money {
        self.net_cashflow
    }

    /// 返回从自由现金增加的金额。
    pub(crate) const fn cash_increase(&self) -> Money {
        self.cash_increase
    }

    /// 返回为负净现金流从自由现金扣除的金额。
    pub(crate) const fn cash_decrease(&self) -> Money {
        self.cash_decrease
    }

    /// 返回通过认证融资补足的金额。
    pub(crate) const fn loan_increase(&self) -> Money {
        self.loan_increase
    }

    /// 返回转为债务的不足金额。
    pub(crate) const fn debt_increase(&self) -> Money {
        self.debt_increase
    }

    /// 返回相对持仓成本的已实现盈亏。
    pub(crate) const fn realized_pnl(&self) -> Money {
        self.realized_pnl
    }

    /// 返回结算前持仓版本。
    pub(crate) const fn before_position_version(&self) -> u64 {
        self.before_position_version
    }

    /// 返回结算前持仓载荷哈希。
    pub(crate) fn before_position_hash(&self) -> &str {
        &self.before_position_hash
    }

    /// 返回结算后持仓版本。
    pub(crate) const fn after_position_version(&self) -> u64 {
        self.after_position_version
    }

    /// 返回结算后持仓载荷哈希。
    pub(crate) fn after_position_hash(&self) -> &str {
        &self.after_position_hash
    }

    /// 返回与快照状态哈希绑定的完整回执摘要。
    ///
    /// 摘要覆盖命令、经济条款、canonical 账本交易、现金流和前后持仓证据。快照状态哈希只引用
    /// 该摘要，既保持绑定完整，又避免在 canonical 哈希流中重复写入整段账本 JSON。
    pub(crate) fn receipt_hash(&self) -> Result<String, LiveRuntimeError> {
        let settlement = self.command.settlement();
        let mut writer = CanonicalWriter::new(TERMINATION_RECEIPT_HASH_DOMAIN)
            .map_err(record_canonical_error)?;
        let mut values = vec![
            settlement.command_hash().to_owned(),
            self.terms_hash.clone(),
            self.transaction_id.clone(),
            self.ledger_transaction_json.clone(),
            settlement.account_id().to_owned(),
            settlement.company_id().to_owned(),
            settlement.instrument_id().to_owned(),
            settlement.plan_id().to_owned(),
            settlement.quote_id().to_owned(),
            settlement.quote_hash().to_owned(),
            settlement.expected_company_state_hash().to_owned(),
            settlement.expected_market_evidence_hash().to_owned(),
            settlement.expected_generation_id().to_string(),
            settlement.settlement_game_day().to_string(),
            settlement.state_generation().to_string(),
            self.settled_quantity.units().to_string(),
            self.gross_notional.minor_units().to_string(),
            self.explicit_haircut.minor_units().to_string(),
            self.gross_cashflow.minor_units().to_string(),
            self.carrying_amount.minor_units().to_string(),
            self.termination_fee.minor_units().to_string(),
            self.net_cashflow.minor_units().to_string(),
            self.cash_increase.minor_units().to_string(),
            self.cash_decrease.minor_units().to_string(),
            self.debt_increase.minor_units().to_string(),
            self.realized_pnl.minor_units().to_string(),
            self.before_position_version.to_string(),
            self.before_position_hash.clone(),
            self.after_position_version.to_string(),
            self.after_position_hash.clone(),
        ];
        if self.loan_increase.minor_units() > 0 {
            values.push("loanIncrease:present".to_owned());
            values.push(self.loan_increase.minor_units().to_string());
        }
        if let Some(value) = self.command.explicit_audit_batch_identity_hash() {
            values.push("auditBatchIdentityHash:explicit".to_owned());
            values.push(value.to_owned());
        }
        for value in values {
            writer.text(&value).map_err(record_canonical_error)?;
        }
        Ok(writer.finish_hex())
    }

    pub(crate) fn rekey_company_catalog(
        &self,
        rekey: &CompanyCatalogRustRekeyV1,
    ) -> Result<Self, LiveRuntimeError> {
        let command = self.command.rekey_company_catalog(rekey)?;
        let terms_hash = compute_terms_hash(&command)?;
        let legacy_transaction = sxb_ledger::decode_transaction_json(&self.ledger_transaction_json)
            .map_err(|error| {
                record_failure(format!(
                    "termination receipt ledger transaction decoding failed: {error}"
                ))
            })?;
        let mapped_transaction = legacy_transaction
            .rekey_company_catalog(
                &rekey.instrument_ids,
                &rekey.termination_batch_identity_hashes,
            )
            .map_err(|error| {
                record_failure(format!(
                    "termination receipt ledger transaction rekey failed: {error}"
                ))
            })?;
        let ledger_transaction_json = sxb_ledger::encode_transaction_json(&mapped_transaction)
            .map_err(|error| {
                record_failure(format!(
                    "termination receipt ledger transaction encoding failed: {error}"
                ))
            })?;
        Self::new(
            command,
            terms_hash,
            mapped_transaction.transaction_id().to_owned(),
            ledger_transaction_json,
            self.settled_quantity,
            self.gross_notional,
            self.explicit_haircut,
            self.gross_cashflow,
            self.carrying_amount,
            self.termination_fee,
            self.net_cashflow,
            self.cash_increase,
            self.cash_decrease,
            self.debt_increase,
            self.realized_pnl,
            self.before_position_version,
            rekey.position_payload_hash(&self.before_position_hash)?,
            self.after_position_version,
            rekey.position_payload_hash(&self.after_position_hash)?,
        )
    }
}

/// 终止记录 owner，按幂等键存储并提供交易身份派生索引。
///
/// 快照只序列化确定排序的记录向量；两个索引在恢复时重建并逐项交叉校验，避免同一事实
/// 在存档中保存三份后发生静默分叉。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub(crate) struct LiveTerminationReceiptStoreV1 {
    by_idempotency_key: BTreeMap<String, LiveTerminationSettlementRecordV1>,
    transaction_to_idempotency: BTreeMap<String, String>,
}

impl LiveTerminationReceiptStoreV1 {
    /// 从确定排序的记录向量重建双索引 owner。
    pub(crate) fn new(
        mut records: Vec<LiveTerminationSettlementRecordV1>,
    ) -> Result<Self, LiveRuntimeError> {
        if records.len() > MAX_TERMINATION_RECEIPTS {
            return Err(record_failure(format!(
                "termination receipt count exceeds {MAX_TERMINATION_RECEIPTS}"
            )));
        }
        records.sort_by(|left, right| {
            left.command
                .settlement()
                .idempotency_key()
                .cmp(right.command.settlement().idempotency_key())
        });
        let mut by_idempotency_key = BTreeMap::new();
        let mut transaction_to_idempotency = BTreeMap::new();
        for record in records {
            let idempotency_key = record.command.settlement().idempotency_key().to_owned();
            if by_idempotency_key
                .insert(idempotency_key.clone(), record.clone())
                .is_some()
            {
                return Err(record_failure(
                    "termination receipt idempotency key is duplicated",
                ));
            }
            if transaction_to_idempotency
                .insert(record.transaction_id.clone(), idempotency_key)
                .is_some()
            {
                return Err(record_failure(
                    "termination receipt transaction identity is duplicated",
                ));
            }
        }
        Ok(Self {
            by_idempotency_key,
            transaction_to_idempotency,
        })
    }

    /// 按幂等键读取持久化记录。
    pub(crate) fn by_idempotency_key(
        &self,
        idempotency_key: &str,
    ) -> Option<&LiveTerminationSettlementRecordV1> {
        self.by_idempotency_key.get(idempotency_key)
    }

    /// 按交易身份读取持久化记录。
    pub(crate) fn by_transaction_id(
        &self,
        transaction_id: &str,
    ) -> Option<&LiveTerminationSettlementRecordV1> {
        self.transaction_to_idempotency
            .get(transaction_id)
            .and_then(|idempotency_key| self.by_idempotency_key.get(idempotency_key))
    }

    /// 返回按幂等键确定排序的只读记录。
    pub(crate) fn records(&self) -> impl Iterator<Item = &LiveTerminationSettlementRecordV1> {
        self.by_idempotency_key.values()
    }

    pub(crate) fn rekey_company_catalog(
        &self,
        rekey: &CompanyCatalogRustRekeyV1,
    ) -> Result<Self, LiveRuntimeError> {
        let mut records = Vec::with_capacity(self.by_idempotency_key.len());
        for record in self.by_idempotency_key.values() {
            records.push(record.rekey_company_catalog(rekey)?);
        }
        Self::new(records)
    }

    /// 返回记录数量。
    pub(crate) fn len(&self) -> usize {
        self.by_idempotency_key.len()
    }

    /// 追加一条新记录并重建索引；重复身份或容量溢出时拒绝。
    pub(crate) fn with_inserted(
        &self,
        record: LiveTerminationSettlementRecordV1,
    ) -> Result<Self, LiveRuntimeError> {
        if self
            .by_idempotency_key
            .contains_key(record.command.settlement().idempotency_key())
        {
            return Err(record_failure(
                "termination receipt idempotency key is already stored",
            ));
        }
        if self
            .transaction_to_idempotency
            .contains_key(&record.transaction_id)
        {
            return Err(record_failure(
                "termination receipt transaction identity is already stored",
            ));
        }
        let mut records = self.records().cloned().collect::<Vec<_>>();
        records.push(record);
        Self::new(records)
    }

    /// 校验回执双索引与账本终止交易严格一一对应。
    ///
    /// 该检查同时覆盖两个方向：回执不得引用缺失或不同载荷的交易，账本中的终止交易也不得
    /// 缺失持久化回执。旧版只含终止交易的存档会在这里显式失败，不能继续用当前持仓补造历史。
    pub(crate) fn validate_against_ledger(
        &self,
        ledger: &InMemoryStagedLedger,
    ) -> Result<(), LiveRuntimeError> {
        if self.by_idempotency_key.len() != self.transaction_to_idempotency.len() {
            return Err(record_failure(
                "termination receipt indexes contain different entry counts",
            ));
        }
        for (transaction_id, idempotency_key) in &self.transaction_to_idempotency {
            let record = self
                .by_idempotency_key
                .get(idempotency_key)
                .ok_or_else(|| {
                    record_failure("termination transaction index points to a missing record")
                })?;
            if record.transaction_id != *transaction_id {
                return Err(record_failure(
                    "termination transaction index disagrees with its record",
                ));
            }
        }
        let snapshot = ledger.capture_snapshot().map_err(|error| {
            record_failure(format!(
                "termination receipt ledger snapshot failed: {error}"
            ))
        })?;
        for record in self.by_idempotency_key.values() {
            let settlement = record.command.settlement();
            let transaction = ledger
                .find_committed_transaction(settlement.account_id(), record.transaction_id())
                .ok_or_else(|| {
                    record_failure(
                        "termination receipt references a missing committed ledger transaction",
                    )
                })?;
            record.require_ledger_transaction(transaction)?;
            if transaction.tick() != settlement.state_generation() {
                return Err(record_failure(
                    "termination receipt transaction tick differs from its command",
                ));
            }
        }
        for (account_id, transactions) in snapshot.transactions_by_account() {
            for transaction in transactions {
                if transaction.kind() == LedgerTransactionKind::TerminationSettlement {
                    let Some(record) = self.by_transaction_id(transaction.transaction_id()) else {
                        if is_abi6_legacy_termination_transaction(transaction) {
                            continue;
                        }
                        return Err(record_failure(format!(
                            "ABI7 termination transaction {} in account {account_id} has no receipt",
                            transaction.transaction_id()
                        )));
                    };
                    if record.command().settlement().account_id() != account_id {
                        return Err(record_failure(
                            "termination receipt account differs from the ledger partition",
                        ));
                    }
                }
            }
        }
        Ok(())
    }
}

/// 已提交终止结算的完整经济回执。
///
/// 回执不替代账本或持仓 owner；它把同一终止命令的现金、费用、成本和仓位版本证据集中到
/// 一个只读值中，供 ABI、审计和 UI 读取。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveTerminationSettlementReceiptV1 {
    record: LiveTerminationSettlementRecordV1,
    replayed: bool,
}

impl LiveTerminationSettlementReceiptV1 {
    /// 返回与终止批次合约一致的审计身份。
    pub fn audit_batch_identity_hash(&self) -> Result<String, LiveRuntimeError> {
        self.record.audit_batch_identity_hash()
    }

    /// 返回终止账本交易身份。
    #[must_use]
    pub fn transaction_id(&self) -> &str {
        self.record.transaction_id()
    }

    /// 返回终止账本交易的精确 canonical JSON。
    #[must_use]
    pub fn ledger_transaction_json(&self) -> &str {
        self.record.ledger_transaction_json()
    }

    /// 判断本次调用是否精确重放既有交易。
    #[must_use]
    pub const fn replayed(&self) -> bool {
        self.replayed
    }

    /// 返回已结算多头数量。
    #[must_use]
    pub const fn settled_quantity(&self) -> Quantity {
        self.record.settled_quantity()
    }

    /// 返回已认证参考价。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.record.reference_price()
    }

    /// 返回未扣折价和费用前的名义金额。
    #[must_use]
    pub const fn gross_notional(&self) -> Money {
        self.record.gross_notional()
    }

    /// 返回显式终止折价。
    #[must_use]
    pub const fn explicit_haircut(&self) -> Money {
        self.record.explicit_haircut()
    }

    /// 返回扣除显式折价后的金额。
    #[must_use]
    pub const fn gross_cashflow(&self) -> Money {
        self.record.gross_cashflow()
    }

    /// 返回已结算持仓成本。
    #[must_use]
    pub const fn carrying_amount(&self) -> Money {
        self.record.carrying_amount()
    }

    /// 返回终止费用。
    #[must_use]
    pub const fn termination_fee(&self) -> Money {
        self.record.termination_fee()
    }

    /// 返回费用后的有符号净现金流。
    #[must_use]
    pub const fn net_cashflow(&self) -> Money {
        self.record.net_cashflow()
    }

    /// 返回从自由现金增加的金额。
    #[must_use]
    pub const fn cash_increase(&self) -> Money {
        self.record.cash_increase()
    }

    /// 返回为负净现金流从自由现金扣除的金额。
    #[must_use]
    pub const fn cash_decrease(&self) -> Money {
        self.record.cash_decrease()
    }

    /// 返回本次终止结算使用的认证融资。
    #[must_use]
    pub const fn loan_increase(&self) -> Money {
        self.record.loan_increase()
    }

    /// 返回转为债务的不足金额。
    #[must_use]
    pub const fn debt_increase(&self) -> Money {
        self.record.debt_increase()
    }

    /// 返回相对持仓成本的已实现盈亏。
    #[must_use]
    pub const fn realized_pnl(&self) -> Money {
        self.record.realized_pnl()
    }

    /// 返回结算前持仓版本。
    #[must_use]
    pub const fn before_position_version(&self) -> Option<u64> {
        Some(self.record.before_position_version())
    }

    /// 返回结算前持仓载荷哈希。
    #[must_use]
    pub fn before_position_hash(&self) -> Option<&str> {
        Some(self.record.before_position_hash())
    }

    /// 返回结算后持仓版本。
    #[must_use]
    pub const fn after_position_version(&self) -> Option<u64> {
        Some(self.record.after_position_version())
    }

    /// 返回结算后持仓载荷哈希。
    #[must_use]
    pub fn after_position_hash(&self) -> Option<&str> {
        Some(self.record.after_position_hash())
    }
}

/// 终止结算在两个 owner 私有候选上的完整执行结果。
pub(crate) struct LiveTerminationSettlementExecutionV1 {
    receipt: LiveTerminationSettlementReceiptV1,
    ledger: InMemoryStagedLedger,
    positions: RuntimePositionSnapshotV1,
    receipts: LiveTerminationReceiptStoreV1,
}

impl LiveTerminationSettlementExecutionV1 {
    /// 返回已提交或已重放回执。
    pub(crate) const fn receipt(&self) -> &LiveTerminationSettlementReceiptV1 {
        &self.receipt
    }

    /// 返回新的账本 owner 候选。
    pub(crate) const fn ledger(&self) -> &InMemoryStagedLedger {
        &self.ledger
    }

    /// 返回新的持仓快照。
    pub(crate) const fn positions(&self) -> &RuntimePositionSnapshotV1 {
        &self.positions
    }

    /// 返回新的终止回执 owner 候选。
    pub(crate) const fn receipts(&self) -> &LiveTerminationReceiptStoreV1 {
        &self.receipts
    }
}

/// 在隔离候选上执行一次全量股票终止结算。
///
/// 成功时返回两个 owner 的新值；原账本和持仓不会被修改。调用方在返回值完整构造后再一次性
/// 替换运行时 owner，从而保持跨账本/持仓提交的原子可见性。
#[allow(clippy::too_many_arguments)]
#[allow(dead_code)]
pub(crate) fn execute_termination_cash_settlement(
    command: &LiveTerminationSettlementCommandV1,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    ledger: &InMemoryStagedLedger,
    positions: &InMemoryPositionLotStore,
    orders: &InMemoryOrderOwner,
    receipts: &LiveTerminationReceiptStoreV1,
) -> Result<LiveTerminationSettlementExecutionV1, LiveRuntimeError> {
    execute_termination_cash_settlement_with_loan_capacity(
        command,
        generation_id,
        day_id,
        tick,
        ledger,
        positions,
        orders,
        receipts,
        Money::zero(),
    )
}

/// 在隔离候选上执行全量终止结算，并允许使用已认证融资容量。
#[allow(clippy::too_many_arguments)]
pub(crate) fn execute_termination_cash_settlement_with_loan_capacity(
    command: &LiveTerminationSettlementCommandV1,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    ledger: &InMemoryStagedLedger,
    positions: &InMemoryPositionLotStore,
    orders: &InMemoryOrderOwner,
    receipts: &LiveTerminationReceiptStoreV1,
    loan_capacity: Money,
) -> Result<LiveTerminationSettlementExecutionV1, LiveRuntimeError> {
    if loan_capacity.is_negative() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "termination loan capacity must be non-negative",
        ));
    }
    let settlement = command.settlement();
    if settlement.expected_generation_id() != generation_id {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "termination generation is stale",
        ));
    }
    let terms_hash = compute_terms_hash(command)?;
    let audit_batch_identity_hash = command.audit_batch_identity_hash()?;
    let transaction_id = format!("term-tx-{audit_batch_identity_hash}");
    if let Some(record) = receipts.by_idempotency_key(settlement.idempotency_key()) {
        if !record.matches_command(command)? {
            return Err(failure(
                LiveRuntimeErrorCode::IdempotencyConflict,
                "termination idempotency key already belongs to different economic terms",
            ));
        }
        return replay_persisted_receipt(
            command,
            generation_id,
            ledger.clone(),
            positions,
            receipts.clone(),
            record,
        );
    }
    if let Some(record) = receipts.by_transaction_id(transaction_id.as_str()) {
        if !record.matches_command(command)? {
            return Err(failure(
                LiveRuntimeErrorCode::IdempotencyConflict,
                "termination transaction identity already belongs to different economic terms",
            ));
        }
        return replay_persisted_receipt(
            command,
            generation_id,
            ledger.clone(),
            positions,
            receipts.clone(),
            record,
        );
    }
    if let Some(existing) = ledger.find_committed_transaction_by_idempotency_key(
        settlement.account_id(),
        settlement.idempotency_key(),
    ) {
        if existing.transaction_id() != transaction_id {
            return Err(failure(
                LiveRuntimeErrorCode::IdempotencyConflict,
                "termination idempotency key already belongs to different economic terms",
            ));
        }
        return Err(failure(
            LiveRuntimeErrorCode::RecoveryRequired,
            format!(
                "termination transaction {} has no persisted receipt evidence",
                existing.transaction_id()
            ),
        ));
    }
    if let Some(existing) =
        ledger.find_committed_transaction(settlement.account_id(), transaction_id.as_str())
    {
        return Err(failure(
            LiveRuntimeErrorCode::RecoveryRequired,
            format!(
                "termination transaction {} has no persisted receipt evidence",
                existing.transaction_id()
            ),
        ));
    }
    if settlement.settlement_game_day() != day_id {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "termination game day does not match the committed runtime",
        ));
    }
    if settlement.state_generation() != tick {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "termination state generation does not match the committed tick",
        ));
    }
    if orders.has_active_order(settlement.account_id(), settlement.instrument_id()) {
        return Err(failure(
            LiveRuntimeErrorCode::OrderRejected,
            "termination requires no active order for the instrument",
        ));
    }

    let before_version = positions.committed_version(settlement.account_id());
    let before_hash = positions
        .committed_payload_hash(settlement.account_id())
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::PositionRejected,
                format!("termination position evidence failed: {error}"),
            )
        })?;
    let account_lots = positions.lots(settlement.account_id());
    let instrument_lots = account_lots
        .iter()
        .filter(|lot| lot.instrument_id() == settlement.instrument_id())
        .collect::<Vec<_>>();
    let settled_units = total_units(&instrument_lots)?;
    if settled_units == 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InsufficientPosition,
            "termination has no positive position to settle",
        ));
    }
    let settled_quantity = Quantity::from_units(settled_units).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("termination quantity is invalid: {error}"),
        )
    })?;
    let carrying_amount = lot_carrying(&instrument_lots)?;
    let cash_free = ledger
        .account_projection(settlement.account_id())
        .balance_of(AccountCode::CashFree)
        .net_debit()
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::LedgerRejected,
                format!("termination cash projection failed: {error}"),
            )
        })?;
    let economics = TerminationEconomics::compute(
        command,
        settled_quantity,
        carrying_amount,
        cash_free,
        loan_capacity,
    )?;

    let after_version = before_version.checked_add(1).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "termination position version overflow",
        )
    })?;
    let mut remaining_lots = account_lots
        .iter()
        .filter(|lot| lot.instrument_id() != settlement.instrument_id())
        .cloned()
        .collect::<Vec<_>>();
    remaining_lots.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });

    let mut position_candidate = positions
        .prepare_lots(settlement.account_id(), after_version, remaining_lots)
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::PositionRejected,
                format!("termination position candidate failed: {error}"),
            )
        })?;
    let mut next_positions = positions.clone();
    next_positions
        .publish_prepared(&mut position_candidate)
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::PositionRejected,
                format!("termination position publication failed: {error}"),
            )
        })?;
    let after_hash = next_positions
        .committed_payload_hash(settlement.account_id())
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::PositionRejected,
                format!("termination after-position evidence failed: {error}"),
            )
        })?;

    let postings = build_postings(
        settlement.instrument_id(),
        settled_quantity,
        carrying_amount,
        &economics,
        audit_batch_identity_hash.as_str(),
    )?;
    let source_business_key = format!(
        "sector_bourse.termination-batch/{audit_batch_identity_hash}/v{TERMINATION_CASHFLOW_VERSION}"
    );
    let transaction = LedgerTransaction::new(
        transaction_id.clone(),
        settlement.account_id().to_owned(),
        settlement.idempotency_key().to_owned(),
        tick,
        LedgerTransactionKind::TerminationSettlement,
        LedgerStatus::Committed,
        Some(format!(
            "{TERMINATION_RECEIPT_EVENT_PREFIX}{audit_batch_identity_hash}"
        )),
        Some(source_business_key),
        Some(audit_batch_identity_hash),
        Some(TERMINATION_CASHFLOW_VERSION),
        postings,
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::LedgerRejected,
            format!("termination ledger transaction failed: {error}"),
        )
    })?;

    let mut next_ledger = ledger.clone();
    let current_version = next_ledger.current_version(settlement.account_id());
    let request = AtomicTransactionRequest::new(
        transaction.clone(),
        generation_id,
        LedgerPartitionVersion::from_count(current_version.value()),
    );
    match next_ledger.execute_atomic_batch(&[request], generation_id) {
        sxb_ledger::AtomicCommitResult::Committed | sxb_ledger::AtomicCommitResult::Replayed => {}
        sxb_ledger::AtomicCommitResult::Rejected(error) => {
            return Err(map_atomic_ledger_error(error));
        }
    }
    let committed = next_ledger
        .find_committed_transaction(settlement.account_id(), transaction_id.as_str())
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "termination ledger committed without readable evidence",
            )
        })?;
    if committed != &transaction {
        return Err(failure(
            LiveRuntimeErrorCode::RecoveryRequired,
            "termination ledger evidence differs from the planned transaction",
        ));
    }

    let record = LiveTerminationSettlementRecordV1::new(
        command.clone(),
        terms_hash,
        transaction_id,
        sxb_ledger::encode_transaction_json(&transaction).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::LedgerRejected,
                format!("termination transaction encoding failed: {error}"),
            )
        })?,
        settled_quantity,
        economics.gross_notional,
        economics.explicit_haircut,
        economics.gross_cashflow,
        carrying_amount,
        economics.termination_fee,
        economics.net_cashflow,
        economics.cash_increase,
        economics.cash_decrease,
        economics.debt_increase,
        economics.realized_pnl,
        before_version,
        before_hash,
        after_version,
        after_hash,
    )?;
    let next_receipts = receipts.with_inserted(record.clone())?;
    let receipt = LiveTerminationSettlementReceiptV1 {
        record,
        replayed: false,
    };
    Ok(LiveTerminationSettlementExecutionV1 {
        receipt,
        ledger: next_ledger,
        positions: next_positions.capture_snapshot().map_err(|error| {
            failure(
                LiveRuntimeErrorCode::PositionRejected,
                format!("termination position snapshot failed: {error}"),
            )
        })?,
        receipts: next_receipts,
    })
}

#[derive(Clone, Copy, Debug)]
struct TerminationEconomics {
    gross_notional: Money,
    explicit_haircut: Money,
    gross_cashflow: Money,
    termination_fee: Money,
    net_cashflow: Money,
    cash_increase: Money,
    cash_decrease: Money,
    loan_increase: Money,
    debt_increase: Money,
    realized_pnl: Money,
}

impl TerminationEconomics {
    fn compute(
        command: &LiveTerminationSettlementCommandV1,
        quantity: Quantity,
        carrying: Money,
        cash_free: Money,
        loan_capacity: Money,
    ) -> Result<Self, LiveRuntimeError> {
        let gross_notional_units =
            checked_multiply(quantity.units(), command.reference_price().raw())
                .map_err(map_math_error)?;
        let haircut_units = mul_div_half_away(
            gross_notional_units,
            command.explicit_haircut().minor_units(),
            RATE_BPS_RATIO_DENOMINATOR,
        )
        .map_err(map_math_error)?;
        let gross_cashflow_units = gross_notional_units
            .checked_sub(haircut_units)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "termination gross overflow"))?;
        if gross_cashflow_units <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "termination haircut consumes the full gross cashflow",
            ));
        }
        let proportional_fee = mul_div_ceiling(
            gross_cashflow_units,
            command.fee_rate().ppm(),
            RATE_PPM_UNIT_DENOMINATOR,
        )
        .map_err(map_math_error)?;
        let fee_units = proportional_fee
            .checked_add(command.fixed_fee().minor_units())
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "termination fee overflow"))?;
        let net_units = gross_cashflow_units
            .checked_sub(fee_units)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "termination net overflow"))?;
        let (cash_increase, cash_decrease, loan_increase, debt_increase) = if net_units >= 0 {
            (
                Money::from_minor_units(net_units),
                Money::zero(),
                Money::zero(),
                Money::zero(),
            )
        } else {
            let obligation = net_units.checked_neg().ok_or_else(|| {
                failure(LiveRuntimeErrorCode::Overflow, "termination debt overflow")
            })?;
            let paid = cash_free.minor_units().min(obligation);
            let after_cash = obligation.checked_sub(paid).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "termination loan waterfall underflow",
                )
            })?;
            let loan = after_cash.min(loan_capacity.minor_units());
            (
                Money::zero(),
                Money::from_minor_units(paid),
                Money::from_minor_units(loan),
                Money::from_minor_units(after_cash.checked_sub(loan).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "termination debt waterfall underflow",
                    )
                })?),
            )
        };
        let realized_pnl_units = gross_cashflow_units
            .checked_sub(carrying.minor_units())
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "termination PnL overflow"))?;
        Ok(Self {
            gross_notional: Money::from_minor_units(gross_notional_units),
            explicit_haircut: Money::from_minor_units(haircut_units),
            gross_cashflow: Money::from_minor_units(gross_cashflow_units),
            termination_fee: Money::from_minor_units(fee_units),
            net_cashflow: Money::from_minor_units(net_units),
            cash_increase,
            cash_decrease,
            loan_increase,
            debt_increase,
            realized_pnl: Money::from_minor_units(realized_pnl_units),
        })
    }
}

fn build_postings(
    instrument_id: &str,
    quantity: Quantity,
    carrying_amount: Money,
    economics: &TerminationEconomics,
    audit_hash: &str,
) -> Result<Vec<LedgerPosting>, LiveRuntimeError> {
    let mut postings = Vec::new();
    if economics.termination_fee.minor_units() > 0 {
        postings.push(posting(
            AccountCode::FeeExpense,
            economics.termination_fee,
            Money::zero(),
            instrument_id,
            None,
            audit_hash,
            "npc-termination-fee",
        )?);
    }
    postings.push(posting(
        AccountCode::LongPosition,
        Money::zero(),
        carrying_amount,
        instrument_id,
        Some(quantity.units()),
        audit_hash,
        "npc-termination-position",
    )?);
    if economics.cash_increase.minor_units() > 0 {
        postings.push(posting(
            AccountCode::CashFree,
            economics.cash_increase,
            Money::zero(),
            instrument_id,
            None,
            audit_hash,
            "npc-termination-cash",
        )?);
    } else if economics.cash_decrease.minor_units() > 0 {
        postings.push(posting(
            AccountCode::CashFree,
            Money::zero(),
            economics.cash_decrease,
            instrument_id,
            None,
            audit_hash,
            "npc-termination-cash",
        )?);
    }
    if economics.loan_increase.minor_units() > 0 {
        postings.push(posting(
            AccountCode::MarginLoan,
            Money::zero(),
            economics.loan_increase,
            instrument_id,
            None,
            audit_hash,
            "npc-termination-loan",
        )?);
    }
    if economics.debt_increase.minor_units() > 0 {
        postings.push(posting(
            AccountCode::Debt,
            Money::zero(),
            economics.debt_increase,
            instrument_id,
            None,
            audit_hash,
            "npc-termination-debt",
        )?);
    }
    if economics.realized_pnl.minor_units() > 0 {
        postings.push(posting(
            AccountCode::RealizedPnl,
            Money::zero(),
            economics.realized_pnl,
            instrument_id,
            None,
            audit_hash,
            "npc-termination-pnl",
        )?);
    } else if economics.realized_pnl.minor_units() < 0 {
        postings.push(posting(
            AccountCode::RealizedPnl,
            Money::from_minor_units(
                economics
                    .realized_pnl
                    .minor_units()
                    .checked_neg()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "termination PnL negation overflow",
                        )
                    })?,
            ),
            Money::zero(),
            instrument_id,
            None,
            audit_hash,
            "npc-termination-pnl",
        )?);
    }
    Ok(postings)
}

#[allow(clippy::too_many_arguments)]
fn posting(
    account_code: AccountCode,
    debit: Money,
    credit: Money,
    instrument_id: &str,
    quantity: Option<i64>,
    audit_hash: &str,
    memo_key: &str,
) -> Result<LedgerPosting, LiveRuntimeError> {
    LedgerPosting::new(
        account_code,
        debit,
        credit,
        Some(instrument_id.to_owned()),
        quantity,
        Some(audit_hash.to_owned()),
        Some(TERMINATION_CASHFLOW_VERSION),
        Some(memo_key.to_owned()),
    )
    .map_err(|error| {
        failure(
            LiveRuntimeErrorCode::LedgerRejected,
            format!("termination posting failed: {error}"),
        )
    })
}

fn total_units(lots: &[&PositionLotV1]) -> Result<i64, LiveRuntimeError> {
    let mut total = 0_i64;
    for lot in lots {
        let units = i64::try_from(lot.signed_quantity()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "termination lot quantity exceeds signed 64-bit range",
            )
        })?;
        total = total.checked_add(units).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "termination quantity overflow",
            )
        })?;
    }
    Ok(total)
}

fn lot_carrying(lots: &[&PositionLotV1]) -> Result<Money, LiveRuntimeError> {
    let mut total = Money::zero();
    for lot in lots {
        let units = i64::try_from(lot.signed_quantity()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "termination lot quantity exceeds signed 64-bit range",
            )
        })?;
        let value =
            checked_multiply(lot.cost_per_unit().minor_units(), units).map_err(map_math_error)?;
        total = total
            .checked_add(Money::from_minor_units(value))
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    format!("termination carrying amount overflow: {error}"),
                )
            })?;
    }
    Ok(total)
}

fn replay_persisted_receipt(
    command: &LiveTerminationSettlementCommandV1,
    generation_id: GenerationId,
    ledger: InMemoryStagedLedger,
    positions: &InMemoryPositionLotStore,
    receipts: LiveTerminationReceiptStoreV1,
    record: &LiveTerminationSettlementRecordV1,
) -> Result<LiveTerminationSettlementExecutionV1, LiveRuntimeError> {
    let settlement = command.settlement();
    if settlement.expected_generation_id() != generation_id {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "termination replay generation is stale",
        ));
    }
    if !record.matches_command(command)? {
        return Err(failure(
            LiveRuntimeErrorCode::IdempotencyConflict,
            "termination receipt identity conflicts with the requested command",
        ));
    }
    let transaction = ledger
        .find_committed_transaction(settlement.account_id(), record.transaction_id())
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "termination receipt references a missing ledger transaction",
            )
        })?;
    record.require_ledger_transaction(transaction)?;
    let receipt = LiveTerminationSettlementReceiptV1 {
        record: record.clone(),
        replayed: true,
    };
    Ok(LiveTerminationSettlementExecutionV1 {
        receipt,
        ledger,
        positions: positions.capture_snapshot().map_err(|error| {
            failure(
                LiveRuntimeErrorCode::PositionRejected,
                format!("termination replay position snapshot failed: {error}"),
            )
        })?,
        receipts,
    })
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct TerminationReceiptValues {
    settled_quantity: Quantity,
    gross_notional: Money,
    explicit_haircut: Money,
    gross_cashflow: Money,
    carrying_amount: Money,
    termination_fee: Money,
    net_cashflow: Money,
    cash_increase: Money,
    cash_decrease: Money,
    loan_increase: Money,
    debt_increase: Money,
    realized_pnl: Money,
}

fn receipt_values_from_transaction(
    command: &LiveTerminationSettlementCommandV1,
    transaction: &LedgerTransaction,
) -> Result<TerminationReceiptValues, LiveRuntimeError> {
    let settlement = command.settlement();
    let mut settled_units = 0_i64;
    let mut carrying = Money::zero();
    let mut fee = Money::zero();
    let mut cash_debit = Money::zero();
    let mut cash_credit = Money::zero();
    let mut loan = Money::zero();
    let mut debt = Money::zero();
    let mut pnl_debit = Money::zero();
    let mut pnl_credit = Money::zero();
    let mut position_postings = 0_u32;
    let mut fee_postings = 0_u32;
    let mut cash_postings = 0_u32;
    let mut loan_postings = 0_u32;
    let mut debt_postings = 0_u32;
    let mut pnl_postings = 0_u32;
    for posting in transaction.postings() {
        match posting.account_code() {
            AccountCode::LongPosition => {
                position_postings = position_postings.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "termination position posting count overflow",
                    )
                })?;
                if posting.debit_amount().minor_units() != 0
                    || posting.credit_amount().minor_units() <= 0
                    || posting.instrument_id() != Some(settlement.instrument_id())
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "termination position posting has an invalid side or instrument",
                    ));
                }
                settled_units = posting.quantity().ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "termination position posting has no quantity",
                    )
                })?;
                carrying = posting.credit_amount();
            }
            AccountCode::FeeExpense => {
                fee_postings = fee_postings.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "termination fee posting count overflow",
                    )
                })?;
                if posting.credit_amount().minor_units() != 0
                    || posting.debit_amount().minor_units() <= 0
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "termination fee posting has an invalid side",
                    ));
                }
                fee = posting.debit_amount();
            }
            AccountCode::CashFree => {
                cash_postings = cash_postings.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "termination cash posting count overflow",
                    )
                })?;
                if posting.debit_amount().minor_units() > 0
                    && posting.credit_amount().minor_units() > 0
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "termination cash posting has both sides",
                    ));
                }
                cash_debit = posting.debit_amount();
                cash_credit = posting.credit_amount();
            }
            AccountCode::Debt => {
                debt_postings = debt_postings.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "termination debt posting count overflow",
                    )
                })?;
                if posting.debit_amount().minor_units() != 0
                    || posting.credit_amount().minor_units() <= 0
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "termination debt posting has an invalid side",
                    ));
                }
                debt = posting.credit_amount();
            }
            AccountCode::MarginLoan => {
                loan_postings = loan_postings.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "termination loan posting count overflow",
                    )
                })?;
                if posting.debit_amount().minor_units() != 0
                    || posting.credit_amount().minor_units() <= 0
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "termination loan posting has an invalid side",
                    ));
                }
                loan = posting.credit_amount();
            }
            AccountCode::RealizedPnl => {
                pnl_postings = pnl_postings.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "termination PnL posting count overflow",
                    )
                })?;
                pnl_debit = posting.debit_amount();
                pnl_credit = posting.credit_amount();
            }
            _ => {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "termination transaction contains an unexpected account",
                ));
            }
        }
    }
    if position_postings != 1
        || fee_postings > 1
        || cash_postings > 1
        || loan_postings > 1
        || debt_postings > 1
        || pnl_postings > 1
    {
        return Err(failure(
            LiveRuntimeErrorCode::RecoveryRequired,
            "termination transaction posting cardinality is invalid",
        ));
    }
    let settled_quantity = Quantity::from_units(settled_units).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::RecoveryRequired,
            format!("termination replay quantity is invalid: {error}"),
        )
    })?;
    let gross_cashflow = if cash_debit.minor_units() > 0 {
        cash_debit.checked_add(fee).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                format!("termination replay cashflow failed: {error}"),
            )
        })?
    } else {
        fee.checked_sub(
            cash_credit
                .checked_add(loan)
                .and_then(|value| value.checked_add(debt))
                .map_err(|error| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        format!("termination replay obligation failed: {error}"),
                    )
                })?,
        )
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                format!("termination replay gross failed: {error}"),
            )
        })?
    };
    let gross_notional_units =
        checked_multiply(settled_quantity.units(), command.reference_price().raw())
            .map_err(map_math_error)?;
    let explicit_haircut = Money::from_minor_units(
        gross_notional_units
            .checked_sub(gross_cashflow.minor_units())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "termination replay haircut underflow",
                )
            })?,
    );
    let realized_pnl = pnl_credit.checked_sub(pnl_debit).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::RecoveryRequired,
            format!("termination replay PnL failed: {error}"),
        )
    })?;
    let net_cashflow = gross_cashflow.checked_sub(fee).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::RecoveryRequired,
            format!("termination replay net cashflow failed: {error}"),
        )
    })?;
    Ok(TerminationReceiptValues {
        settled_quantity,
        gross_notional: Money::from_minor_units(gross_notional_units),
        explicit_haircut,
        gross_cashflow,
        carrying_amount: carrying,
        termination_fee: fee,
        net_cashflow,
        cash_increase: cash_debit,
        cash_decrease: cash_credit,
        loan_increase: loan,
        debt_increase: debt,
        realized_pnl,
    })
}

fn compute_terms_hash(
    command: &LiveTerminationSettlementCommandV1,
) -> Result<String, LiveRuntimeError> {
    match command.explicit_audit_batch_identity_hash() {
        Some(audit_hash) => compute_hash_inputs(command, Some(audit_hash)),
        None => compute_legacy_terms_hash(command),
    }
}

fn compute_legacy_terms_hash(
    command: &LiveTerminationSettlementCommandV1,
) -> Result<String, LiveRuntimeError> {
    compute_hash_inputs(command, None)
}

fn compute_hash_inputs(
    command: &LiveTerminationSettlementCommandV1,
    audit_batch_identity_hash: Option<&str>,
) -> Result<String, LiveRuntimeError> {
    let mut writer = CanonicalWriter::new(TERMINATION_TERMS_HASH_DOMAIN).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("termination hash domain failed: {error}"),
        )
    })?;
    let mut values = vec![
        command.settlement.command_hash().to_owned(),
        command.reference_price.raw().to_string(),
        command.fee_rate.ppm().to_string(),
        command.fixed_fee.minor_units().to_string(),
        command.explicit_haircut.minor_units().to_string(),
        TERMINATION_CASHFLOW_VERSION.to_string(),
    ];
    if let Some(value) = audit_batch_identity_hash {
        values.push("auditBatchIdentityHash:explicit".to_owned());
        values.push(value.to_owned());
    }
    for value in values {
        writer.text(&value).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("termination hash input failed: {error}"),
            )
        })?;
    }
    Ok(writer.finish_hex())
}

fn map_atomic_ledger_error(error: LedgerError) -> LiveRuntimeError {
    let code = match error.code() {
        sxb_ledger::LedgerErrorCode::IdempotencyKeyConflict
        | sxb_ledger::LedgerErrorCode::TransactionIdConflict => {
            LiveRuntimeErrorCode::IdempotencyConflict
        }
        _ => LiveRuntimeErrorCode::LedgerRejected,
    };
    failure(code, format!("termination ledger rejected: {error}"))
}

fn map_math_error(error: sxb_math::MathError) -> LiveRuntimeError {
    failure(
        LiveRuntimeErrorCode::Overflow,
        format!("termination arithmetic failed: {error}"),
    )
}

fn failure(code: LiveRuntimeErrorCode, diagnostic: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(code, diagnostic)
}

fn record_failure(diagnostic: impl Into<String>) -> LiveRuntimeError {
    failure(LiveRuntimeErrorCode::RecoveryRequired, diagnostic)
}

fn record_canonical_error(error: sxb_canonical::CanonicalError) -> LiveRuntimeError {
    record_failure(format!(
        "termination receipt canonical hashing failed: {error}"
    ))
}

fn is_lower_hex_64(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn is_abi6_legacy_termination_transaction(transaction: &LedgerTransaction) -> bool {
    transaction.kind() == LedgerTransactionKind::TerminationSettlement
        && transaction
            .source_event_id()
            .and_then(|value| value.strip_prefix(ABI6_LEGACY_TERMINATION_EVENT_PREFIX))
            .is_some_and(is_lower_hex_64)
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_ledger::{InMemoryLedger, LedgerPartitionVersion};

    const ACCOUNT: &str = "acct-player";
    const COMPANY: &str = "company-npc";
    const INSTRUMENT: &str = "stock-npc";
    const DAY: u64 = 42;
    const TICK: u64 = 7;

    fn hash(byte: char) -> String {
        byte.to_string().repeat(64)
    }

    fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
        Ok(GenerationId::from_numeric(1)?)
    }

    fn settlement(key: &str) -> Result<TerminationSettlementCommandV1, Box<dyn std::error::Error>> {
        Ok(TerminationSettlementCommandV1::new(
            key.to_owned(),
            ACCOUNT.to_owned(),
            COMPANY.to_owned(),
            INSTRUMENT.to_owned(),
            "plan-termination-1".to_owned(),
            "quote-termination-1".to_owned(),
            hash('a'),
            hash('b'),
            hash('c'),
            generation()?,
            DAY,
            TICK,
        )?)
    }

    fn command(
        key: &str,
        price_raw: i64,
        fixed_fee_minor: i64,
    ) -> Result<LiveTerminationSettlementCommandV1, Box<dyn std::error::Error>> {
        Ok(LiveTerminationSettlementCommandV1::new(
            settlement(key)?,
            Price::from_raw(price_raw)?,
            RatePpm::from_unit_interval(100)?,
            Money::from_minor_units(fixed_fee_minor),
            RateBps::from_minor_units(0)?,
        )?)
    }

    fn command_with_audit(
        key: &str,
        price_raw: i64,
        fixed_fee_minor: i64,
        audit_batch_identity_hash: String,
    ) -> Result<LiveTerminationSettlementCommandV1, Box<dyn std::error::Error>> {
        Ok(
            LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
                settlement(key)?,
                Price::from_raw(price_raw)?,
                RatePpm::from_unit_interval(100)?,
                Money::from_minor_units(fixed_fee_minor),
                RateBps::from_minor_units(0)?,
                audit_batch_identity_hash,
            )?,
        )
    }

    fn base_state() -> Result<
        (
            InMemoryStagedLedger,
            InMemoryPositionLotStore,
            InMemoryOrderOwner,
        ),
        Box<dyn std::error::Error>,
    > {
        let lot = PositionLotV1::new(
            "lot-1".to_owned(),
            INSTRUMENT.to_owned(),
            10,
            0,
            Money::from_minor_units(1_000),
            "fill-opening".to_owned(),
        )?;
        let cash = Money::from_minor_units(100_000);
        let carrying = Money::from_minor_units(10_000);
        let opening = LedgerTransaction::new(
            "open-account".to_owned(),
            ACCOUNT.to_owned(),
            "open/account".to_owned(),
            0,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::CashFree, cash)?,
                LedgerPosting::debit_posting(AccountCode::LongPosition, carrying)?,
                LedgerPosting::credit_posting(
                    AccountCode::ExternalFleet,
                    cash.checked_add(carrying)?,
                )?,
            ],
        )?;
        let mut ledger = InMemoryStagedLedger::new(InMemoryLedger::new());
        ledger.commit_direct(opening)?;
        let mut positions = InMemoryPositionLotStore::empty();
        positions.commit(ACCOUNT, 1, vec![lot])?;
        Ok((ledger, positions, InMemoryOrderOwner::empty()?))
    }

    #[test]
    fn termination_settles_all_units_and_replays_from_persisted_evidence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (ledger, positions, orders) = base_state()?;
        let receipts = LiveTerminationReceiptStoreV1::default();
        let command = command("termination-key-1", 20_000, 100)?;
        let first = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &receipts,
        )?;
        let first_receipt = first.receipt();
        assert!(!first_receipt.replayed());
        assert_eq!(first_receipt.settled_quantity().units(), 10);
        assert_eq!(first_receipt.gross_notional().minor_units(), 200_000);
        assert_eq!(first_receipt.explicit_haircut(), Money::zero());
        assert_eq!(first_receipt.gross_cashflow().minor_units(), 200_000);
        assert_eq!(first_receipt.carrying_amount().minor_units(), 10_000);
        assert_eq!(first_receipt.termination_fee().minor_units(), 120);
        assert_eq!(first_receipt.net_cashflow().minor_units(), 199_880);
        assert_eq!(first_receipt.cash_increase().minor_units(), 199_880);
        assert_eq!(first_receipt.debt_increase(), Money::zero());
        assert_eq!(first_receipt.realized_pnl().minor_units(), 190_000);
        assert_eq!(first_receipt.before_position_version(), Some(1));
        assert!(first_receipt.before_position_hash().is_some());
        assert_eq!(first_receipt.after_position_version(), Some(2));
        assert_eq!(
            first_receipt
                .after_position_hash()
                .map(str::len)
                .unwrap_or_default(),
            64
        );
        let encoded_transaction =
            sxb_ledger::decode_transaction_json(first_receipt.ledger_transaction_json())?;
        assert_eq!(
            encoded_transaction.transaction_id(),
            first_receipt.transaction_id()
        );
        assert_eq!(
            encoded_transaction.kind(),
            LedgerTransactionKind::TerminationSettlement
        );

        let next_positions = InMemoryPositionLotStore::restore_snapshot(first.positions())?;
        assert!(next_positions.lots(ACCOUNT).is_empty());
        assert_eq!(
            first
                .ledger()
                .account_projection(ACCOUNT)
                .balance_of(AccountCode::CashFree)
                .net_debit()?
                .minor_units(),
            299_880
        );

        let replay = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            first.ledger(),
            &next_positions,
            &orders,
            first.receipts(),
        )?;
        assert!(replay.receipt().replayed());
        assert_eq!(
            replay.receipt().transaction_id(),
            first_receipt.transaction_id()
        );
        assert_eq!(
            replay.receipt().before_position_version(),
            first_receipt.before_position_version()
        );
        assert_eq!(
            replay.receipt().before_position_hash(),
            first_receipt.before_position_hash()
        );
        assert_eq!(
            replay.receipt().after_position_version(),
            first_receipt.after_position_version()
        );
        assert_eq!(
            replay.receipt().after_position_hash(),
            first_receipt.after_position_hash()
        );
        assert_eq!(
            replay.ledger().capture_snapshot()?,
            first.ledger().capture_snapshot()?
        );
        assert_eq!(replay.positions(), first.positions());
        Ok(())
    }

    #[test]
    fn termination_uses_certified_loan_before_debt() -> Result<(), Box<dyn std::error::Error>> {
        let (mut ledger, positions, orders) = base_state()?;
        let cash = ledger
            .account_projection(ACCOUNT)
            .balance_of(AccountCode::CashFree)
            .net_debit()?;
        ledger.commit_direct(LedgerTransaction::new(
            "drain-cash".to_owned(),
            ACCOUNT.to_owned(),
            "drain-cash-key".to_owned(),
            0,
            LedgerTransactionKind::Withdrawal,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::ExternalFleet, cash)?,
                LedgerPosting::credit_posting(AccountCode::CashFree, cash)?,
            ],
        )?)?;
        let command = command("termination-loan-waterfall", 1, 100)?;
        let first = execute_termination_cash_settlement_with_loan_capacity(
            &command,
            generation()?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &LiveTerminationReceiptStoreV1::default(),
            Money::from_minor_units(50),
        )?;
        let receipt = first.receipt();
        assert_eq!(receipt.loan_increase(), Money::from_minor_units(50));
        assert_eq!(receipt.debt_increase(), Money::from_minor_units(41));
        assert_eq!(receipt.cash_decrease(), Money::zero());
        let projection = first.ledger().account_projection(ACCOUNT);
        assert_eq!(
            projection.balance_of(AccountCode::MarginLoan).credit(),
            Money::from_minor_units(50)
        );
        assert_eq!(
            projection.balance_of(AccountCode::Debt).credit(),
            Money::from_minor_units(41)
        );
        Ok(())
    }

    #[test]
    fn explicit_audit_batch_identity_drives_ledger_fence_and_replay(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (ledger, positions, orders) = base_state()?;
        let audit_hash = hash('d');
        let command = command_with_audit(
            "termination-audit-identity",
            20_000,
            100,
            audit_hash.clone(),
        )?;
        let first = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &LiveTerminationReceiptStoreV1::default(),
        )?;
        assert_eq!(first.receipt().audit_batch_identity_hash()?, audit_hash);
        assert_eq!(
            first.receipt().transaction_id(),
            format!("term-tx-{audit_hash}")
        );
        let transaction = first
            .ledger()
            .find_committed_transaction(ACCOUNT, first.receipt().transaction_id())
            .ok_or("audit termination transaction is missing")?;
        assert_eq!(
            transaction.termination_batch_identity_hash(),
            Some(audit_hash.as_str())
        );
        assert_eq!(
            transaction.source_event_id(),
            Some(format!("term-receipt-{audit_hash}").as_str())
        );

        let replay = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            first.ledger(),
            &InMemoryPositionLotStore::restore_snapshot(first.positions())?,
            &orders,
            first.receipts(),
        )?;
        assert!(replay.receipt().replayed());
        assert_eq!(replay.receipt().audit_batch_identity_hash()?, audit_hash);
        Ok(())
    }

    #[test]
    fn exact_replay_survives_later_tick_and_reacquired_position(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (ledger, positions, orders) = base_state()?;
        let receipts = LiveTerminationReceiptStoreV1::default();
        let command = command("termination-key-late-replay", 20_000, 100)?;
        let first = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &receipts,
        )?;
        let mut reacquired = InMemoryPositionLotStore::restore_snapshot(first.positions())?;
        reacquired.commit(
            ACCOUNT,
            3,
            vec![PositionLotV1::new(
                "lot-after-settlement".to_owned(),
                INSTRUMENT.to_owned(),
                2,
                TICK + 1,
                Money::from_minor_units(2_000),
                "fill-after-settlement".to_owned(),
            )?],
        )?;
        let replay = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY + 1,
            TICK + 1,
            first.ledger(),
            &reacquired,
            &orders,
            first.receipts(),
        )?;
        assert!(replay.receipt().replayed());
        assert_eq!(
            replay.receipt().after_position_version(),
            first.receipt().after_position_version()
        );
        assert_eq!(
            replay.receipt().after_position_hash(),
            first.receipt().after_position_hash()
        );
        assert_eq!(replay.positions(), &reacquired.capture_snapshot()?);
        assert_eq!(
            replay.ledger().capture_snapshot()?,
            first.ledger().capture_snapshot()?
        );
        Ok(())
    }

    #[test]
    fn committed_termination_without_receipt_requires_recovery(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (ledger, positions, orders) = base_state()?;
        let receipts = LiveTerminationReceiptStoreV1::default();
        let command = command("termination-key-missing-receipt", 20_000, 100)?;
        let first = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &receipts,
        )?;
        let recovery = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            first.ledger(),
            &InMemoryPositionLotStore::restore_snapshot(first.positions())?,
            &orders,
            &LiveTerminationReceiptStoreV1::default(),
        )
        .err()
        .ok_or("termination without receipt unexpectedly replayed")?;
        assert_eq!(recovery.code(), LiveRuntimeErrorCode::RecoveryRequired);
        Ok(())
    }

    #[test]
    fn abi6_legacy_termination_transaction_remains_readable_but_not_replayable(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (ledger, positions, orders) = base_state()?;
        let command = command("termination-key-abi6-legacy", 20_000, 100)?;
        let first = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &LiveTerminationReceiptStoreV1::default(),
        )?;
        let record = first
            .receipts()
            .records()
            .next()
            .ok_or("new termination record is missing")?;
        let settlement = record.command().settlement();
        let current = first
            .ledger()
            .find_committed_transaction(ACCOUNT, record.transaction_id())
            .ok_or("new termination transaction is missing")?;
        let legacy_transaction = LedgerTransaction::new(
            current.transaction_id().to_owned(),
            current.account_id().to_owned(),
            current.idempotency_key().to_owned(),
            current.tick(),
            current.kind(),
            current.status(),
            Some(format!(
                "{ABI6_LEGACY_TERMINATION_EVENT_PREFIX}{}",
                record.terms_hash()
            )),
            current.source_business_key().map(str::to_owned),
            current.termination_batch_identity_hash().map(str::to_owned),
            current.settlement_cashflow_version(),
            current.postings().to_vec(),
        )?;
        let mut legacy_ledger = ledger;
        legacy_ledger.commit_direct(legacy_transaction)?;
        LiveTerminationReceiptStoreV1::default().validate_against_ledger(&legacy_ledger)?;

        let recovery = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK,
            &legacy_ledger,
            &InMemoryPositionLotStore::restore_snapshot(first.positions())?,
            &orders,
            &LiveTerminationReceiptStoreV1::default(),
        )
        .err()
        .ok_or("ABI6 legacy termination unexpectedly replayed")?;
        assert_eq!(recovery.code(), LiveRuntimeErrorCode::RecoveryRequired);
        assert_eq!(settlement.account_id(), ACCOUNT);
        Ok(())
    }

    #[test]
    fn changed_economic_terms_with_same_idempotency_key_are_rejected_without_mutation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (ledger, positions, orders) = base_state()?;
        let receipts = LiveTerminationReceiptStoreV1::default();
        let first_command = command("termination-key-conflict", 20_000, 100)?;
        let first = execute_termination_cash_settlement(
            &first_command,
            generation()?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &receipts,
        )?;
        let ledger_before_conflict = first.ledger().capture_snapshot()?;
        let positions_before_conflict = first.positions().clone();
        let conflicting = command("termination-key-conflict", 21_000, 100)?;
        let error = match execute_termination_cash_settlement(
            &conflicting,
            generation()?,
            DAY,
            TICK,
            first.ledger(),
            &InMemoryPositionLotStore::restore_snapshot(first.positions())?,
            &orders,
            first.receipts(),
        ) {
            Ok(_) => return Err("changed termination terms unexpectedly succeeded".into()),
            Err(error) => error,
        };
        assert_eq!(error.code(), LiveRuntimeErrorCode::IdempotencyConflict);
        assert_eq!(first.ledger().capture_snapshot()?, ledger_before_conflict);
        assert_eq!(first.positions(), &positions_before_conflict);
        assert_ne!(ledger_before_conflict, ledger.capture_snapshot()?);
        assert_ne!(positions_before_conflict, positions.capture_snapshot()?);
        Ok(())
    }

    #[test]
    fn stale_generation_or_tick_is_rejected_before_owner_changes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (ledger, positions, orders) = base_state()?;
        let receipts = LiveTerminationReceiptStoreV1::default();
        let command = command("termination-key-stale", 20_000, 100)?;
        let stale_tick = execute_termination_cash_settlement(
            &command,
            generation()?,
            DAY,
            TICK + 1,
            &ledger,
            &positions,
            &orders,
            &receipts,
        )
        .err()
        .ok_or("stale tick unexpectedly succeeded")?;
        assert_eq!(stale_tick.code(), LiveRuntimeErrorCode::InvalidCommand);

        let stale_generation = execute_termination_cash_settlement(
            &command,
            GenerationId::from_numeric(2)?,
            DAY,
            TICK,
            &ledger,
            &positions,
            &orders,
            &receipts,
        )
        .err()
        .ok_or("stale generation unexpectedly succeeded")?;
        assert_eq!(
            stale_generation.code(),
            LiveRuntimeErrorCode::InvalidCommand
        );
        assert_eq!(positions.committed_version(ACCOUNT), 1);
        assert_eq!(
            ledger.current_version(ACCOUNT),
            LedgerPartitionVersion::from_count(1)
        );
        Ok(())
    }

    fn termination_rekey_mapping() -> CompanyCatalogRustRekeyV1 {
        CompanyCatalogRustRekeyV1 {
            company_ids: BTreeMap::from([(COMPANY.to_owned(), "company-migrated".to_owned())]),
            termination_plan_ids: BTreeMap::from([(
                "plan-termination-1".to_owned(),
                "plan-termination-migrated".to_owned(),
            )]),
            termination_quote_ids: BTreeMap::from([(
                "quote-termination-1".to_owned(),
                "quote-termination-migrated".to_owned(),
            )]),
            termination_quote_hashes: BTreeMap::from([(hash('a'), hash('1'))]),
            termination_company_state_hashes: BTreeMap::from([(hash('b'), hash('2'))]),
            termination_market_evidence_hashes: BTreeMap::from([(hash('c'), hash('3'))]),
            ..CompanyCatalogRustRekeyV1::default()
        }
    }

    #[test]
    fn explicit_and_legacy_termination_receipts_rekey_with_provenance_fallback(
    ) -> Result<(), Box<dyn std::error::Error>> {
        for explicit in [false, true] {
            let (ledger, positions, orders) = base_state()?;
            let command = if explicit {
                command_with_audit("termination-key-rekey", 20_000, 100, hash('d'))?
            } else {
                command("termination-key-rekey", 20_000, 100)?
            };
            let first = execute_termination_cash_settlement(
                &command,
                generation()?,
                DAY,
                TICK,
                &ledger,
                &positions,
                &orders,
                &LiveTerminationReceiptStoreV1::default(),
            )?;
            let record = first
                .receipts()
                .records()
                .next()
                .ok_or("termination record is missing")?;
            let legacy_audit = record.audit_batch_identity_hash()?;
            let mut mapping = termination_rekey_mapping();
            if explicit {
                mapping
                    .termination_batch_identity_hashes
                    .insert(legacy_audit, hash('4'));
            } else {
                let mapped_command = record.command().rekey_company_catalog(&mapping)?;
                let target_audit = compute_legacy_terms_hash(&mapped_command)?;
                assert_ne!(target_audit, legacy_audit);
                mapping
                    .termination_batch_identity_hashes
                    .insert(legacy_audit, target_audit);
            }
            let mapped_before = hash('5');
            mapping.position_payload_hashes.insert(
                record.before_position_hash().to_owned(),
                mapped_before.clone(),
            );
            mapping.validate()?;

            let migrated = record.rekey_company_catalog(&mapping)?;
            assert_eq!(
                migrated.command().settlement().company_id(),
                "company-migrated"
            );
            assert_eq!(migrated.before_position_hash(), mapped_before);
            assert_eq!(
                migrated.after_position_hash(),
                record.after_position_hash(),
                "missing historical position payload mapping must preserve provenance"
            );
            assert_eq!(
                migrated.transaction_id(),
                format!("term-tx-{}", migrated.audit_batch_identity_hash()?)
            );
            let transaction =
                sxb_ledger::decode_transaction_json(migrated.ledger_transaction_json())?;
            assert_eq!(transaction.transaction_id(), migrated.transaction_id());
            assert_eq!(
                transaction.termination_batch_identity_hash(),
                Some(migrated.audit_batch_identity_hash()?.as_str())
            );
            let store = LiveTerminationReceiptStoreV1::new(vec![migrated.clone()])?;
            assert_eq!(
                store.by_transaction_id(migrated.transaction_id()),
                Some(&migrated)
            );

            let mut missing = mapping;
            missing.termination_plan_ids.clear();
            assert!(record.rekey_company_catalog(&missing).is_err());
        }
        Ok(())
    }
}
