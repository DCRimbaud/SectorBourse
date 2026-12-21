//! NPC 终止纯域工作流、结算输入闭包与两阶段提交候选。
//!
//! 状态机拥有价格记录、执行计划、流动性报价、账户队列、批次、现金流和幂等结算条目。
//! `prepare_settlement` 只计算并验证候选，不修改账本、持仓、公司生命周期或任何游戏钱包；
//! 外层在候选上原子应用宿主 owner 后调用 `commit_prepared_settlement` 发布终止域快照。

use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::CanonicalWriter;
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_types::{
    GenerationId, Money, Price, Quantity, RateBps, RatePpm, RATE_PPM_UNIT_DENOMINATOR,
};

use super::termination_identity::{
    termination_batch_identity_hash, TerminationBatchIdentityPartsV1,
};
use super::termination_pricing::{
    deferral_reason, derived_id, exact_candidate_key, exact_candidate_key_for_record,
    price_series_id, quantized_median, reference_basis, require_hash, require_identifier,
    sample_window_hash, select_price_samples, text, writer, TerminationClosingPriceHistoryV1,
    TerminationPriceRecordResultV1, TerminationPriceRequestV1, TerminationReferencePricePolicyV1,
};
use super::{
    validate_termination_liquidity_quote_references, CompanyTerminationEventV1, SettlementError,
    TerminationBatchQuoteRefV1, TerminationCashflowQuoteRefV1, TerminationExecutionBatchV1,
    TerminationExecutionPlanStatusV1, TerminationExecutionPlanV1, TerminationExecutionQueueV1,
    TerminationFeePolicyV1, TerminationKindV1, TerminationLiquidityQuoteStatusV1,
    TerminationLiquidityQuoteV1, TerminationPriceReasonCodeV1, TerminationPriceRecordV1,
    TerminationPriceStatusV1, TerminationQueueStatusV1, TerminationSettlementCashflowV1,
    TerminationSettlementCommandV1, TerminationSettlementReasonCodeV1,
    TerminationSettlementResultV1, TerminationSettlementStatusV1,
    TerminationStoreSettlementEntryV1, TerminationStoreSnapshotV1,
};

const CASHFLOW_VERSION: u32 = 1;
const CASHFLOW_ID_DOMAIN: &str = "termination-cashflow";
const LEDGER_TRANSACTION_ID_DOMAIN: &str = "termination-ledger-transaction";
const QUEUE_ID_DOMAIN: &str = "termination-execution-queue";
const BATCH_ID_DOMAIN: &str = "termination-execution-batch";
const PLAN_ID_DOMAIN: &str = "termination-execution-plan";
const PRICE_RECORD_ID_DOMAIN: &str = "termination-price-record";
const HAIRCUT_DENOMINATOR: i64 = 100_000_000;
const MARKET_CLOCK_HASH_DOMAIN: &str = "COMMITTED_MARKET_CLOCK_V1";

/// 终止计划签发结果类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationExecutionPlanOutcomeV1 {
    /// 新建计划。
    Created,
    /// 与既有计划完全一致。
    Existing,
    /// 相同计划身份对应不同载荷。
    Conflict,
    /// 创建前校验失败。
    Rejected,
}

/// 终止计划签发请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationExecutionPlanRequestV1 {
    termination_event_id: String,
    price_record_id: String,
    plan_policy_version: u32,
    fee_policy: TerminationFeePolicyV1,
    budget_policy_id: String,
    budget_policy_version: u32,
    budget_policy_hash: String,
    issued_tick: u64,
    state_generation: u64,
}

impl TerminationExecutionPlanRequestV1 {
    /// 创建计划签发请求。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        termination_event_id: String,
        price_record_id: String,
        plan_policy_version: u32,
        fee_policy: TerminationFeePolicyV1,
        budget_policy_id: String,
        budget_policy_version: u32,
        budget_policy_hash: String,
        issued_tick: u64,
        state_generation: u64,
    ) -> Result<Self, SettlementError> {
        if plan_policy_version == 0
            || plan_policy_version > i32::MAX as u32
            || budget_policy_version == 0
            || budget_policy_version > i32::MAX as u32
            || issued_tick > i64::MAX as u64
            || state_generation > i64::MAX as u64
        {
            return Err(SettlementError::new(
                "termination plan request versions, tick, or generation are invalid",
            ));
        }
        Ok(Self {
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
            price_record_id: require_identifier(price_record_id, "price_record_id", 160)?,
            plan_policy_version,
            fee_policy,
            budget_policy_id: require_identifier(budget_policy_id, "budget_policy_id", 128)?,
            budget_policy_version,
            budget_policy_hash: require_hash(budget_policy_hash, "budget_policy_hash")?,
            issued_tick,
            state_generation,
        })
    }

    /// 返回终止事件标识。
    #[must_use]
    pub fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    /// 返回价格记录标识。
    #[must_use]
    pub fn price_record_id(&self) -> &str {
        &self.price_record_id
    }

    /// 返回计划策略版本。
    #[must_use]
    pub const fn plan_policy_version(&self) -> u32 {
        self.plan_policy_version
    }

    /// 返回费用策略。
    #[must_use]
    pub const fn fee_policy(&self) -> &TerminationFeePolicyV1 {
        &self.fee_policy
    }

    /// 返回预算策略标识。
    #[must_use]
    pub fn budget_policy_id(&self) -> &str {
        &self.budget_policy_id
    }

    /// 返回预算策略版本。
    #[must_use]
    pub const fn budget_policy_version(&self) -> u32 {
        self.budget_policy_version
    }

    /// 返回预算策略哈希。
    #[must_use]
    pub fn budget_policy_hash(&self) -> &str {
        &self.budget_policy_hash
    }

    /// 返回签发 tick。
    #[must_use]
    pub const fn issued_tick(&self) -> u64 {
        self.issued_tick
    }

    /// 返回签发状态代次。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }
}

/// 一次计划签发的结构化结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationExecutionPlanResultV1 {
    outcome: TerminationExecutionPlanOutcomeV1,
    plan: Option<TerminationExecutionPlanV1>,
    price_record: Option<TerminationPriceRecordV1>,
}

impl TerminationExecutionPlanResultV1 {
    /// 创建新建计划结果。
    #[must_use]
    pub fn created(plan: TerminationExecutionPlanV1, record: TerminationPriceRecordV1) -> Self {
        Self {
            outcome: TerminationExecutionPlanOutcomeV1::Created,
            plan: Some(plan),
            price_record: Some(record),
        }
    }

    /// 创建精确既有计划结果。
    #[must_use]
    pub fn existing(plan: TerminationExecutionPlanV1, record: TerminationPriceRecordV1) -> Self {
        Self {
            outcome: TerminationExecutionPlanOutcomeV1::Existing,
            plan: Some(plan),
            price_record: Some(record),
        }
    }

    /// 创建冲突结果。
    #[must_use]
    pub fn conflict() -> Self {
        Self {
            outcome: TerminationExecutionPlanOutcomeV1::Conflict,
            plan: None,
            price_record: None,
        }
    }

    /// 创建拒绝结果。
    #[must_use]
    pub fn rejected() -> Self {
        Self {
            outcome: TerminationExecutionPlanOutcomeV1::Rejected,
            plan: None,
            price_record: None,
        }
    }

    /// 返回结果类别。
    #[must_use]
    pub const fn outcome(&self) -> TerminationExecutionPlanOutcomeV1 {
        self.outcome
    }

    /// 返回新建或既有计划。
    #[must_use]
    pub const fn plan(&self) -> Option<&TerminationExecutionPlanV1> {
        self.plan.as_ref()
    }

    /// 返回绑定价格记录。
    #[must_use]
    pub const fn price_record(&self) -> Option<&TerminationPriceRecordV1> {
        self.price_record.as_ref()
    }
}

/// 登记已提交流动性报价的幂等结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationQuoteRegistrationOutcomeV1 {
    /// 新报价已登记。
    Created,
    /// 精确既有报价已存在。
    Existing,
    /// 报价身份或逻辑身份被不同载荷复用。
    Conflict,
}

/// 公司工具生命周期子集。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationInstrumentLifecycleV1 {
    /// 活跃。
    Active,
    /// 暂停。
    Suspended,
    /// 等待退市结算。
    DelistPending,
    /// 已完成结算。
    Settled,
}

/// 终止结算所需的公司生命周期投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationCompanyStateV1 {
    lifecycle: TerminationInstrumentLifecycleV1,
    listed: bool,
    state_hash: String,
}

impl TerminationCompanyStateV1 {
    /// 创建公司生命周期投影。
    pub fn new(
        lifecycle: TerminationInstrumentLifecycleV1,
        listed: bool,
        state_hash: String,
    ) -> Result<Self, SettlementError> {
        Ok(Self {
            lifecycle,
            listed,
            state_hash: require_hash(state_hash, "company_state_hash")?,
        })
    }

    /// 返回工具生命周期。
    #[must_use]
    pub const fn lifecycle(&self) -> TerminationInstrumentLifecycleV1 {
        self.lifecycle
    }

    /// 返回是否仍上市。
    #[must_use]
    pub const fn listed(&self) -> bool {
        self.listed
    }

    /// 返回公司状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 已提交公共市场时钟投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationMarketClockV1 {
    tick: u64,
    day_id: u64,
    market_evidence_hash: String,
    mark_quote_hashes: BTreeMap<String, String>,
}

impl TerminationMarketClockV1 {
    /// 创建已提交公共市场时钟投影。
    pub fn new(
        tick: u64,
        day_id: u64,
        market_evidence_hash: String,
        mark_quote_hashes: BTreeMap<String, String>,
    ) -> Result<Self, SettlementError> {
        if tick > i64::MAX as u64 || day_id > i64::MAX as u64 || mark_quote_hashes.is_empty() {
            return Err(SettlementError::new(
                "termination market clock tick, day, or quotes are invalid",
            ));
        }
        let mut checked = BTreeMap::new();
        for (instrument_id, quote_hash) in mark_quote_hashes {
            checked.insert(
                require_identifier(instrument_id, "instrument_id", 128)?,
                require_hash(quote_hash, "mark_quote_hash")?,
            );
        }
        let market_evidence_hash = require_hash(market_evidence_hash, "market_evidence_hash")?;
        if compute_market_evidence_hash(tick, day_id, &checked)? != market_evidence_hash {
            return Err(SettlementError::new(
                "termination market evidence hash does not close",
            ));
        }
        Ok(Self {
            tick,
            day_id,
            market_evidence_hash,
            mark_quote_hashes: checked,
        })
    }

    /// 返回市场 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回市场日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回市场证据哈希。
    #[must_use]
    pub fn market_evidence_hash(&self) -> &str {
        &self.market_evidence_hash
    }

    /// 返回指定标的的净价哈希。
    #[must_use]
    pub fn mark_quote_hash(&self, instrument_id: &str) -> Option<&str> {
        self.mark_quote_hashes
            .get(instrument_id)
            .map(String::as_str)
    }
}

/// 按已提交市场时钟的规范字段重算市场证据哈希。
pub fn termination_market_evidence_hash(
    tick: u64,
    day_id: u64,
    mark_quote_hashes: &BTreeMap<String, String>,
) -> Result<String, SettlementError> {
    if tick > i64::MAX as u64 || day_id > i64::MAX as u64 || mark_quote_hashes.is_empty() {
        return Err(SettlementError::new(
            "termination market clock tick, day, or quotes are invalid",
        ));
    }
    let mut checked = BTreeMap::new();
    for (instrument_id, quote_hash) in mark_quote_hashes {
        checked.insert(
            require_identifier(instrument_id.to_owned(), "instrument_id", 128)?,
            require_hash(quote_hash.to_owned(), "mark_quote_hash")?,
        );
    }
    compute_market_evidence_hash(tick, day_id, &checked)
}

fn compute_market_evidence_hash(
    tick: u64,
    day_id: u64,
    mark_quote_hashes: &BTreeMap<String, String>,
) -> Result<String, SettlementError> {
    let mut writer = writer(MARKET_CLOCK_HASH_DOMAIN)?;
    text(&mut writer, &tick.to_string())?;
    text(&mut writer, &day_id.to_string())?;
    text(&mut writer, &mark_quote_hashes.len().to_string())?;
    for (instrument_id, quote_hash) in mark_quote_hashes {
        text(&mut writer, instrument_id)?;
        text(&mut writer, quote_hash)?;
    }
    Ok(writer.finish_hex())
}

/// 终止标的的已提交净价投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationMarketMarkV1 {
    instrument_id: String,
    mark_quote_hash: String,
    snapshot_state_version: u64,
}

impl TerminationMarketMarkV1 {
    /// 创建净价投影。
    pub fn new(
        instrument_id: String,
        mark_quote_hash: String,
        snapshot_state_version: u64,
    ) -> Result<Self, SettlementError> {
        if snapshot_state_version > i64::MAX as u64 {
            return Err(SettlementError::new(
                "market mark snapshot state version exceeds signed 64-bit range",
            ));
        }
        Ok(Self {
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            mark_quote_hash: require_hash(mark_quote_hash, "mark_quote_hash")?,
            snapshot_state_version,
        })
    }

    /// 返回标的标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回净价哈希。
    #[must_use]
    pub fn mark_quote_hash(&self) -> &str {
        &self.mark_quote_hash
    }

    /// 返回快照状态版本。
    #[must_use]
    pub const fn snapshot_state_version(&self) -> u64 {
        self.snapshot_state_version
    }
}

/// 单个正多头持仓批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationPositionLotV1 {
    lot_id: String,
    instrument_id: String,
    signed_quantity: u64,
    opened_tick: u64,
    cost_per_unit: Money,
    source_fill_id: String,
}

impl TerminationPositionLotV1 {
    /// 创建一个严格正数量的持仓批次。
    pub fn new(
        lot_id: String,
        instrument_id: String,
        signed_quantity: u64,
        opened_tick: u64,
        cost_per_unit: Money,
        source_fill_id: String,
    ) -> Result<Self, SettlementError> {
        if signed_quantity == 0
            || signed_quantity > i64::MAX as u64
            || opened_tick > i64::MAX as u64
            || cost_per_unit.minor_units() <= 0
        {
            return Err(SettlementError::new(
                "termination position lot quantity, tick, or cost is invalid",
            ));
        }
        Ok(Self {
            lot_id: require_identifier(lot_id, "lot_id", 128)?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            signed_quantity,
            opened_tick,
            cost_per_unit,
            source_fill_id: require_identifier(source_fill_id, "source_fill_id", 128)?,
        })
    }

    /// 返回批次标识。
    #[must_use]
    pub fn lot_id(&self) -> &str {
        &self.lot_id
    }

    /// 返回标的标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回正数量。
    #[must_use]
    pub const fn signed_quantity(&self) -> u64 {
        self.signed_quantity
    }

    /// 返回开仓 tick。
    #[must_use]
    pub const fn opened_tick(&self) -> u64 {
        self.opened_tick
    }

    /// 返回每单位成本。
    #[must_use]
    pub const fn cost_per_unit(&self) -> Money {
        self.cost_per_unit
    }

    /// 返回来源成交标识。
    #[must_use]
    pub fn source_fill_id(&self) -> &str {
        &self.source_fill_id
    }

    fn with_quantity(&self, quantity: u64) -> Result<Self, SettlementError> {
        Self::new(
            self.lot_id.clone(),
            self.instrument_id.clone(),
            quantity,
            self.opened_tick,
            self.cost_per_unit,
            self.source_fill_id.clone(),
        )
    }
}

/// 账户持仓批次读取投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationPositionAccountV1 {
    account_id: String,
    version: u64,
    payload_hash: String,
    lots: Vec<TerminationPositionLotV1>,
}

impl TerminationPositionAccountV1 {
    /// 创建账户持仓读取投影；载荷哈希的匹配由结算输入校验。
    pub fn new(
        account_id: String,
        version: u64,
        payload_hash: String,
        lots: Vec<TerminationPositionLotV1>,
    ) -> Result<Self, SettlementError> {
        if version > i64::MAX as u64 {
            return Err(SettlementError::new(
                "position version exceeds signed 64-bit range",
            ));
        }
        let mut lot_ids = BTreeSet::new();
        for lot in &lots {
            if !lot_ids.insert(lot.lot_id()) {
                return Err(SettlementError::new(
                    "position projection contains duplicate lot identity",
                ));
            }
        }
        Ok(Self {
            account_id: require_identifier(account_id, "account_id", 64)?,
            version,
            payload_hash: require_hash(payload_hash, "payload_hash")?,
            lots,
        })
    }

    /// 返回账户标识。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回持仓版本。
    #[must_use]
    pub const fn version(&self) -> u64 {
        self.version
    }

    /// 返回声明的持仓载荷哈希。
    #[must_use]
    pub fn payload_hash(&self) -> &str {
        &self.payload_hash
    }

    /// 返回完整有序批次。
    #[must_use]
    pub fn lots(&self) -> &[TerminationPositionLotV1] {
        &self.lots
    }

    /// 按当前批次顺序重新计算载荷哈希。
    pub fn recomputed_payload_hash(&self) -> Result<String, SettlementError> {
        termination_position_payload_hash(&self.account_id, self.version, &self.lots)
    }
}

/// 按规范长度前缀规则计算持仓载荷哈希；批次顺序参与哈希。
pub fn termination_position_payload_hash(
    account_id: &str,
    version: u64,
    lots: &[TerminationPositionLotV1],
) -> Result<String, SettlementError> {
    let account_id = require_identifier(account_id.to_owned(), "account_id", 64)?;
    if version > i64::MAX as u64 {
        return Err(SettlementError::new(
            "position version exceeds signed 64-bit range",
        ));
    }
    let mut writer = CanonicalWriter::new(&account_id)
        .map_err(|failure| SettlementError::new(format!("position hash failed: {failure}")))?;
    text(&mut writer, &version.to_string())?;
    for lot in lots {
        text(&mut writer, lot.lot_id())?;
        text(&mut writer, lot.instrument_id())?;
        text(&mut writer, &lot.signed_quantity().to_string())?;
        text(&mut writer, &lot.opened_tick().to_string())?;
        text(&mut writer, &lot.cost_per_unit().minor_units().to_string())?;
        text(&mut writer, lot.source_fill_id())?;
    }
    Ok(writer.finish_hex())
}

/// 现金账户证据核验状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationCashEvidenceStatusV1 {
    /// 快照与已提交账本闭合。
    Match,
    /// 快照与账本不一致。
    Mismatch,
    /// 账户不存在。
    MissingAccount,
}

/// 终止结算所需的现金账户与账本版本投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationCashAccountEvidenceV1 {
    cash_free: Money,
    ledger_version: u64,
    current_ledger_version: u64,
    evidence_status: TerminationCashEvidenceStatusV1,
}

impl TerminationCashAccountEvidenceV1 {
    /// 创建现金账户证据投影。
    pub fn new(
        cash_free: Money,
        ledger_version: u64,
        current_ledger_version: u64,
        evidence_status: TerminationCashEvidenceStatusV1,
    ) -> Result<Self, SettlementError> {
        if cash_free.is_negative()
            || ledger_version > i64::MAX as u64
            || current_ledger_version > i64::MAX as u64
        {
            return Err(SettlementError::new(
                "cash account evidence amount or versions are invalid",
            ));
        }
        Ok(Self {
            cash_free,
            ledger_version,
            current_ledger_version,
            evidence_status,
        })
    }

    /// 返回可用现金。
    #[must_use]
    pub const fn cash_free(&self) -> Money {
        self.cash_free
    }

    /// 返回快照账本版本。
    #[must_use]
    pub const fn ledger_version(&self) -> u64 {
        self.ledger_version
    }

    /// 返回当前账本版本。
    #[must_use]
    pub const fn current_ledger_version(&self) -> u64 {
        self.current_ledger_version
    }

    /// 返回证据状态。
    #[must_use]
    pub const fn evidence_status(&self) -> TerminationCashEvidenceStatusV1 {
        self.evidence_status
    }
}

/// 结算输入中的完整宿主证据闭包。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationSettlementInputV1 {
    generation_id: GenerationId,
    company: Option<TerminationCompanyStateV1>,
    market_clock: Option<TerminationMarketClockV1>,
    mark: Option<TerminationMarketMarkV1>,
    positions: TerminationPositionAccountV1,
    cash_account: TerminationCashAccountEvidenceV1,
    active_orders: bool,
    other_accounts_have_long_position: bool,
    ledger_transaction: Option<LedgerTransaction>,
}

impl TerminationSettlementInputV1 {
    /// 创建完整结算输入；缺失公司和市场数据用 `None` 显式表达。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        generation_id: GenerationId,
        company: Option<TerminationCompanyStateV1>,
        market_clock: Option<TerminationMarketClockV1>,
        mark: Option<TerminationMarketMarkV1>,
        positions: TerminationPositionAccountV1,
        cash_account: TerminationCashAccountEvidenceV1,
        active_orders: bool,
        other_accounts_have_long_position: bool,
        ledger_transaction: Option<LedgerTransaction>,
    ) -> Self {
        Self {
            generation_id,
            company,
            market_clock,
            mark,
            positions,
            cash_account,
            active_orders,
            other_accounts_have_long_position,
            ledger_transaction,
        }
    }

    /// 返回保存代次围栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回公司生命周期投影。
    #[must_use]
    pub const fn company(&self) -> Option<&TerminationCompanyStateV1> {
        self.company.as_ref()
    }

    /// 返回公共市场时钟。
    #[must_use]
    pub const fn market_clock(&self) -> Option<&TerminationMarketClockV1> {
        self.market_clock.as_ref()
    }

    /// 返回标的净价投影。
    #[must_use]
    pub const fn mark(&self) -> Option<&TerminationMarketMarkV1> {
        self.mark.as_ref()
    }

    /// 返回账户持仓投影。
    #[must_use]
    pub const fn positions(&self) -> &TerminationPositionAccountV1 {
        &self.positions
    }

    /// 返回现金账户证据。
    #[must_use]
    pub const fn cash_account(&self) -> &TerminationCashAccountEvidenceV1 {
        &self.cash_account
    }

    /// 返回是否存在活动订单。
    #[must_use]
    pub const fn active_orders(&self) -> bool {
        self.active_orders
    }

    /// 返回除当前账户外是否存在其他公司多头。
    #[must_use]
    pub const fn other_accounts_have_long_position(&self) -> bool {
        self.other_accounts_have_long_position
    }

    /// 返回供重放核对、按已提交交易身份查得的账本交易。
    #[must_use]
    pub const fn ledger_transaction(&self) -> Option<&LedgerTransaction> {
        self.ledger_transaction.as_ref()
    }
}

/// 剩余多头归零后由外层公司 owner 发布的结算迁移描述。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationCompanySettlementV1 {
    company_id: String,
    expected_company_state_hash: String,
    cashflow_id: String,
    cashflow_payload_hash: String,
    settlement_game_day: u64,
}

impl TerminationCompanySettlementV1 {
    fn new(
        company_id: String,
        expected_company_state_hash: String,
        cashflow_id: String,
        cashflow_payload_hash: String,
        settlement_game_day: u64,
    ) -> Result<Self, SettlementError> {
        Ok(Self {
            company_id: require_identifier(company_id, "company_id", 128)?,
            expected_company_state_hash: require_hash(
                expected_company_state_hash,
                "expected_company_state_hash",
            )?,
            cashflow_id: require_identifier(cashflow_id, "cashflow_id", 160)?,
            cashflow_payload_hash: require_hash(cashflow_payload_hash, "cashflow_payload_hash")?,
            settlement_game_day,
        })
    }

    /// 返回公司标识。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回迁移前公司状态哈希。
    #[must_use]
    pub fn expected_company_state_hash(&self) -> &str {
        &self.expected_company_state_hash
    }

    /// 返回触发生命周期迁移的现金流标识。
    #[must_use]
    pub fn cashflow_id(&self) -> &str {
        &self.cashflow_id
    }

    /// 返回触发生命周期迁移的现金流载荷哈希。
    #[must_use]
    pub fn cashflow_payload_hash(&self) -> &str {
        &self.cashflow_payload_hash
    }

    /// 返回结算游戏日。
    #[must_use]
    pub const fn settlement_game_day(&self) -> u64 {
        self.settlement_game_day
    }
}

/// 结算候选要求外层一次原子应用的宿主效果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationSettlementHostEffectsV1 {
    base_store_hash: String,
    command: TerminationSettlementCommandV1,
    ledger_transaction: LedgerTransaction,
    next_position_account: TerminationPositionAccountV1,
    company_settlement: Option<TerminationCompanySettlementV1>,
}

impl TerminationSettlementHostEffectsV1 {
    /// 返回候选基于的终止域快照哈希。
    #[must_use]
    pub fn base_store_hash(&self) -> &str {
        &self.base_store_hash
    }

    /// 返回冻结结算命令。
    #[must_use]
    pub const fn command(&self) -> &TerminationSettlementCommandV1 {
        &self.command
    }

    /// 返回待外层提交的账本交易。
    #[must_use]
    pub const fn ledger_transaction(&self) -> &LedgerTransaction {
        &self.ledger_transaction
    }

    /// 返回结算后的完整账户持仓投影。
    #[must_use]
    pub const fn next_position_account(&self) -> &TerminationPositionAccountV1 {
        &self.next_position_account
    }

    /// 返回可选的最终公司结算迁移描述。
    #[must_use]
    pub const fn company_settlement(&self) -> Option<&TerminationCompanySettlementV1> {
        self.company_settlement.as_ref()
    }
}

/// 一次结算准备的完整提案。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationSettlementProposalV1 {
    result: TerminationSettlementResultV1,
    batch: Option<TerminationExecutionBatchV1>,
    cashflow: Option<TerminationSettlementCashflowV1>,
    queue: Option<TerminationExecutionQueueV1>,
    host_effects: Option<TerminationSettlementHostEffectsV1>,
}

impl TerminationSettlementProposalV1 {
    fn failed(result: TerminationSettlementResultV1) -> Self {
        Self {
            result,
            batch: None,
            cashflow: None,
            queue: None,
            host_effects: None,
        }
    }

    fn replayed(
        batch: TerminationExecutionBatchV1,
        cashflow: TerminationSettlementCashflowV1,
        queue: TerminationExecutionQueueV1,
    ) -> Self {
        Self {
            result: TerminationSettlementResultV1::replayed(
                batch.batch_id().to_owned(),
                cashflow.cashflow_id().to_owned(),
                queue.queue_id().to_owned(),
            ),
            batch: Some(batch),
            cashflow: Some(cashflow),
            queue: Some(queue),
            host_effects: None,
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn prepared(
        base_store_hash: String,
        command: TerminationSettlementCommandV1,
        batch: TerminationExecutionBatchV1,
        cashflow: TerminationSettlementCashflowV1,
        queue: TerminationExecutionQueueV1,
        ledger_transaction: LedgerTransaction,
        next_position_account: TerminationPositionAccountV1,
        company_settlement: Option<TerminationCompanySettlementV1>,
    ) -> Self {
        let result = TerminationSettlementResultV1::applied(
            batch.batch_id().to_owned(),
            cashflow.cashflow_id().to_owned(),
            queue.queue_id().to_owned(),
        );
        Self {
            result,
            batch: Some(batch),
            cashflow: Some(cashflow),
            queue: Some(queue),
            host_effects: Some(TerminationSettlementHostEffectsV1 {
                base_store_hash,
                command,
                ledger_transaction,
                next_position_account,
                company_settlement,
            }),
        }
    }

    /// 返回结构化结算结果。
    #[must_use]
    pub const fn result(&self) -> &TerminationSettlementResultV1 {
        &self.result
    }

    /// 返回成功或重放批次。
    #[must_use]
    pub const fn batch(&self) -> Option<&TerminationExecutionBatchV1> {
        self.batch.as_ref()
    }

    /// 返回成功或重放现金流。
    #[must_use]
    pub const fn cashflow(&self) -> Option<&TerminationSettlementCashflowV1> {
        self.cashflow.as_ref()
    }

    /// 返回成功或重放队列。
    #[must_use]
    pub const fn queue(&self) -> Option<&TerminationExecutionQueueV1> {
        self.queue.as_ref()
    }

    /// 返回待外层原子应用的宿主效果；重放和失败结果无此载荷。
    #[must_use]
    pub const fn host_effects(&self) -> Option<&TerminationSettlementHostEffectsV1> {
        self.host_effects.as_ref()
    }
}

/// NPC 终止工作流纯域状态机。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcTerminationWorkflowV1 {
    store: TerminationStoreSnapshotV1,
    record_id_by_candidate: BTreeMap<String, String>,
}

impl NpcTerminationWorkflowV1 {
    /// 创建一个空的终止工作流。
    pub fn new() -> Result<Self, SettlementError> {
        Self::restore(TerminationStoreSnapshotV1::empty()?)
    }

    /// 从完整 store 快照恢复工作流，并重建精确价格候选索引。
    pub fn restore(store: TerminationStoreSnapshotV1) -> Result<Self, SettlementError> {
        let mut record_id_by_candidate = BTreeMap::new();
        for record in store.price_records() {
            let candidate = exact_candidate_key_for_record(record)?;
            if record_id_by_candidate
                .insert(candidate, record.record_id().to_owned())
                .is_some()
            {
                return Err(SettlementError::new(
                    "termination store contains duplicate exact price candidates",
                ));
            }
        }
        Ok(Self {
            store,
            record_id_by_candidate,
        })
    }

    /// 返回当前完整终止存储快照。
    #[must_use]
    pub const fn store_snapshot(&self) -> &TerminationStoreSnapshotV1 {
        &self.store
    }

    /// 按记录身份查询价格记录。
    #[must_use]
    pub fn price_record(&self, record_id: &str) -> Option<&TerminationPriceRecordV1> {
        self.store
            .price_records()
            .iter()
            .find(|record| record.record_id() == record_id)
    }

    /// 按版本升序返回一个系列的价格记录。
    #[must_use]
    pub fn price_record_versions(&self, record_series_id: &str) -> Vec<&TerminationPriceRecordV1> {
        let mut values = self
            .store
            .price_records()
            .iter()
            .filter(|record| record.record_series_id() == record_series_id)
            .collect::<Vec<_>>();
        values.sort_by_key(|record| record.record_version());
        values
    }

    /// 按计划身份查询执行计划。
    #[must_use]
    pub fn execution_plan(&self, plan_id: &str) -> Option<&TerminationExecutionPlanV1> {
        self.store
            .plans()
            .iter()
            .find(|plan| plan.plan_id() == plan_id)
    }

    /// 按计划和账户查询执行队列。
    #[must_use]
    pub fn execution_queue(
        &self,
        plan_id: &str,
        account_id: &str,
    ) -> Option<&TerminationExecutionQueueV1> {
        self.store
            .queues()
            .iter()
            .find(|queue| queue.plan().plan_id() == plan_id && queue.account_id() == account_id)
    }

    /// 按计划和账户返回批次序列。
    #[must_use]
    pub fn execution_batches(
        &self,
        plan_id: &str,
        account_id: &str,
    ) -> Vec<&TerminationExecutionBatchV1> {
        self.store
            .batches()
            .iter()
            .filter(|batch| batch.plan().plan_id() == plan_id && batch.account_id() == account_id)
            .collect()
    }

    /// 按计划和账户返回现金流序列。
    #[must_use]
    pub fn settlement_cashflows(
        &self,
        plan_id: &str,
        account_id: &str,
    ) -> Vec<&TerminationSettlementCashflowV1> {
        self.store
            .cashflows()
            .iter()
            .filter(|cashflow| cashflow.plan_id() == plan_id && cashflow.account_id() == account_id)
            .collect()
    }

    /// 按幂等键查询结算结果。
    #[must_use]
    pub fn settlement_by_idempotency_key(
        &self,
        idempotency_key: &str,
    ) -> Option<&TerminationSettlementResultV1> {
        self.settlement_entry(idempotency_key)
            .map(TerminationStoreSettlementEntryV1::result)
    }

    /// 按幂等键查询已绑定命令。
    #[must_use]
    pub fn settlement_command(
        &self,
        idempotency_key: &str,
    ) -> Option<&TerminationSettlementCommandV1> {
        self.settlement_entry(idempotency_key)
            .map(TerminationStoreSettlementEntryV1::command)
    }

    /// 按报价身份查询已登记报价。
    #[must_use]
    pub fn liquidity_quote(&self, quote_id: &str) -> Option<&TerminationLiquidityQuoteV1> {
        self.store
            .quotes()
            .iter()
            .find(|quote| quote.quote_id() == quote_id)
    }

    /// 幂等登记一笔已提交流动性报价，并验证其父计划与价格记录闭合。
    pub fn register_quote(
        &mut self,
        quote: TerminationLiquidityQuoteV1,
    ) -> Result<TerminationQuoteRegistrationOutcomeV1, SettlementError> {
        if quote.recompute_hash()? != quote.quote_hash() {
            return Err(SettlementError::new(
                "termination liquidity quote hash mismatch",
            ));
        }
        if let Some(existing) = self.liquidity_quote(quote.quote_id()) {
            return Ok(if existing.quote_hash() == quote.quote_hash() {
                TerminationQuoteRegistrationOutcomeV1::Existing
            } else {
                TerminationQuoteRegistrationOutcomeV1::Conflict
            });
        }
        if self.store.quotes().iter().any(|existing| {
            existing.idempotency_key() == quote.idempotency_key()
                || (existing.plan_id() == quote.plan_id()
                    && existing.plan_hash() == quote.plan_hash()
                    && existing.account_id() == quote.account_id()
                    && existing.settlement_game_day() == quote.settlement_game_day()
                    && existing.state_generation() == quote.state_generation())
        }) {
            return Ok(TerminationQuoteRegistrationOutcomeV1::Conflict);
        }
        let plan = self
            .execution_plan(quote.plan_id())
            .ok_or_else(|| SettlementError::new("termination plan is unavailable"))?;
        let record = self
            .price_record(quote.termination_price_record_id())
            .ok_or_else(|| SettlementError::new("termination price record is unavailable"))?;
        validate_termination_liquidity_quote_references(&quote, plan, record)?;
        let mut quotes = self.store.quotes().to_vec();
        quotes.push(quote);
        let next = TerminationStoreSnapshotV1::new(
            self.store.price_records().to_vec(),
            self.store.plans().to_vec(),
            self.store.settlement_entries().to_vec(),
            self.store.queues().to_vec(),
            self.store.batches().to_vec(),
            self.store.cashflows().to_vec(),
            quotes,
        )?;
        self.store = next;
        Ok(TerminationQuoteRegistrationOutcomeV1::Created)
    }

    /// 评估并幂等追加终止参考价记录。
    pub fn evaluate_price(
        &mut self,
        request: &TerminationPriceRequestV1,
        policy: &TerminationReferencePricePolicyV1,
        history: &TerminationClosingPriceHistoryV1,
        event: &CompanyTerminationEventV1,
    ) -> TerminationPriceRecordResultV1 {
        let Ok(event_hash) = event.recompute_event_hash() else {
            return TerminationPriceRecordResultV1::rejected(
                TerminationPriceReasonCodeV1::HashMismatch,
            );
        };
        if event_hash != event.event_hash() {
            return TerminationPriceRecordResultV1::rejected(
                TerminationPriceReasonCodeV1::HashMismatch,
            );
        }
        if event.event_id() != request.termination_event_id()
            || event.instrument_id() != request.instrument_id()
            || event.kind() != TerminationKindV1::StockDelist
            || event.game_day() > request.game_day()
        {
            return TerminationPriceRecordResultV1::rejected(
                TerminationPriceReasonCodeV1::InvalidRequest,
            );
        }
        let collection_span = request
            .collection_end_game_day()
            .saturating_sub(request.game_day());
        if collection_span > u64::from(policy.max_deferred_collection_days()) {
            return TerminationPriceRecordResultV1::rejected(
                TerminationPriceReasonCodeV1::InvalidRequest,
            );
        }
        if history.instrument_id() != request.instrument_id()
            || history.through_game_day() != request.collection_end_game_day()
        {
            return TerminationPriceRecordResultV1::rejected(
                TerminationPriceReasonCodeV1::HashMismatch,
            );
        }
        let Ok(history_hash) = history.recompute_hash() else {
            return TerminationPriceRecordResultV1::conflict(
                TerminationPriceReasonCodeV1::Conflict,
            );
        };
        if history_hash != history.history_hash() {
            return TerminationPriceRecordResultV1::rejected(
                TerminationPriceReasonCodeV1::HashMismatch,
            );
        }
        let selected = match select_price_samples(history, policy) {
            Ok(value) => value,
            Err(_) => {
                return TerminationPriceRecordResultV1::rejected(
                    TerminationPriceReasonCodeV1::InvalidRequest,
                );
            }
        };
        let deferred = deferral_reason(history, &selected, request, policy);
        let (certified_median, basis) = if deferred.is_none() {
            let median = match quantized_median(&selected, policy) {
                Ok(value) => Some(value),
                Err(_) => {
                    return TerminationPriceRecordResultV1::rejected(
                        TerminationPriceReasonCodeV1::InvalidRequest,
                    );
                }
            };
            (median, Some(reference_basis(&selected, request.game_day())))
        } else {
            (None, None)
        };
        let sample_hash =
            match sample_window_hash(&selected, request.collection_end_game_day(), policy) {
                Ok(value) => value,
                Err(_) => {
                    return TerminationPriceRecordResultV1::rejected(
                        TerminationPriceReasonCodeV1::InvalidRequest,
                    );
                }
            };
        let series_id = match price_series_id(request, policy) {
            Ok(value) => value,
            Err(_) => {
                return TerminationPriceRecordResultV1::rejected(
                    TerminationPriceReasonCodeV1::InvalidRequest,
                );
            }
        };
        let candidate_key = match exact_candidate_key(
            &series_id,
            request.collection_end_game_day(),
            &sample_hash,
            policy.policy_hash(),
            policy.policy_version(),
            policy.algorithm_version(),
        ) {
            Ok(value) => value,
            Err(_) => {
                return TerminationPriceRecordResultV1::rejected(
                    TerminationPriceReasonCodeV1::InvalidRequest,
                );
            }
        };
        if let Some(existing_id) = self.record_id_by_candidate.get(&candidate_key) {
            if let Some(record) = self.price_record(existing_id) {
                match record.recompute_hash() {
                    Ok(hash) if hash == record.record_hash() => {
                        return TerminationPriceRecordResultV1::existing(
                            record.clone(),
                            candidate_key,
                        );
                    }
                    _ => {
                        return TerminationPriceRecordResultV1::conflict(
                            TerminationPriceReasonCodeV1::HashMismatch,
                        );
                    }
                }
            }
            return TerminationPriceRecordResultV1::conflict(
                TerminationPriceReasonCodeV1::Conflict,
            );
        }
        let head = self
            .price_record_versions(&series_id)
            .into_iter()
            .max_by_key(|record| record.record_version())
            .cloned();
        let record_version = match head
            .as_ref()
            .map_or(Some(1_u32), |record| record.record_version().checked_add(1))
        {
            Some(value) if value <= i32::MAX as u32 => value,
            _ => {
                return TerminationPriceRecordResultV1::conflict(
                    TerminationPriceReasonCodeV1::Conflict,
                );
            }
        };
        let idempotency_key = format!("{series_id}|v{record_version}");
        let record_id = match derived_id(PRICE_RECORD_ID_DOMAIN, &idempotency_key) {
            Ok(value) => value,
            Err(_) => {
                return TerminationPriceRecordResultV1::conflict(
                    TerminationPriceReasonCodeV1::Conflict,
                );
            }
        };
        let status = if deferred.is_none() {
            TerminationPriceStatusV1::Certified
        } else {
            TerminationPriceStatusV1::Deferred
        };
        let reason = deferred.unwrap_or(TerminationPriceReasonCodeV1::Certified);
        let record = match TerminationPriceRecordV1::new(
            series_id,
            record_version,
            record_id,
            idempotency_key,
            request.instrument_id().to_owned(),
            request.termination_event_id().to_owned(),
            TerminationKindV1::StockDelist,
            super::TerminationValueKindV1::OfficialClose,
            request.game_day(),
            request.collection_end_game_day(),
            policy.target_window_days(),
            policy.minimum_certified_days(),
            policy.max_latest_snapshot_age_days(),
            policy.max_deferred_collection_days(),
            policy.price_quantum(),
            policy.policy_id().to_owned(),
            policy.policy_version(),
            policy.policy_hash().to_owned(),
            policy.algorithm_version().to_owned(),
            policy.median_rule(),
            selected,
            sample_hash,
            certified_median,
            basis,
            request.record_state_generation(),
            status,
            reason,
            head.map(|record| record.record_id().to_owned()),
            request.created_tick(),
            if status == TerminationPriceStatusV1::Certified {
                Some(request.created_tick())
            } else {
                None
            },
        ) {
            Ok(value) => value,
            Err(_) => {
                return TerminationPriceRecordResultV1::conflict(
                    TerminationPriceReasonCodeV1::Conflict,
                );
            }
        };
        let mut records = self.store.price_records().to_vec();
        records.push(record.clone());
        let next = match TerminationStoreSnapshotV1::new(
            records,
            self.store.plans().to_vec(),
            self.store.settlement_entries().to_vec(),
            self.store.queues().to_vec(),
            self.store.batches().to_vec(),
            self.store.cashflows().to_vec(),
            self.store.quotes().to_vec(),
        ) {
            Ok(value) => value,
            Err(_) => {
                return TerminationPriceRecordResultV1::conflict(
                    TerminationPriceReasonCodeV1::Conflict,
                );
            }
        };
        self.store = next;
        self.record_id_by_candidate
            .insert(candidate_key.clone(), record.record_id().to_owned());
        if record.status() == TerminationPriceStatusV1::Certified {
            TerminationPriceRecordResultV1::created(record, candidate_key)
        } else {
            TerminationPriceRecordResultV1::deferred(record, candidate_key)
        }
    }

    /// 从已认证价格记录签发或幂等返回执行计划。
    pub fn issue_plan(
        &mut self,
        request: &TerminationExecutionPlanRequestV1,
        event: &CompanyTerminationEventV1,
    ) -> TerminationExecutionPlanResultV1 {
        let Some(record) = self.price_record(request.price_record_id()).cloned() else {
            return TerminationExecutionPlanResultV1::rejected();
        };
        if record.status() != TerminationPriceStatusV1::Certified
            || record.recompute_hash().ok().as_deref() != Some(record.record_hash())
        {
            return TerminationExecutionPlanResultV1::rejected();
        }
        if event.event_id() != request.termination_event_id()
            || event.event_id() != record.termination_event_id()
            || event.instrument_id() != record.instrument_id()
            || event.recompute_event_hash().ok().as_deref() != Some(event.event_hash())
            || event.fee_policy_hash() != request.fee_policy().fee_policy_hash()
            || event.termination_fee() != request.fee_policy().fixed_fee()
        {
            return TerminationExecutionPlanResultV1::rejected();
        }
        let plan_id = match derived_id(
            PLAN_ID_DOMAIN,
            &format!(
                "{}|{}|{}",
                request.termination_event_id(),
                record.record_id(),
                request.plan_policy_version()
            ),
        ) {
            Ok(value) => value,
            Err(_) => return TerminationExecutionPlanResultV1::rejected(),
        };
        let candidate = match TerminationExecutionPlanV1::new(
            plan_id.clone(),
            plan_id,
            request.plan_policy_version(),
            &record,
            request.fee_policy(),
            request.budget_policy_id().to_owned(),
            request.budget_policy_version(),
            request.budget_policy_hash().to_owned(),
            request.issued_tick(),
            request.state_generation(),
        ) {
            Ok(value) => value,
            Err(_) => return TerminationExecutionPlanResultV1::rejected(),
        };
        if let Some(existing) = self.execution_plan(candidate.plan_id()).cloned() {
            return if existing.plan_hash() == candidate.plan_hash() {
                TerminationExecutionPlanResultV1::existing(existing, record)
            } else {
                TerminationExecutionPlanResultV1::conflict()
            };
        }
        let mut plans = self.store.plans().to_vec();
        plans.push(candidate.clone());
        let next = match TerminationStoreSnapshotV1::new(
            self.store.price_records().to_vec(),
            plans,
            self.store.settlement_entries().to_vec(),
            self.store.queues().to_vec(),
            self.store.batches().to_vec(),
            self.store.cashflows().to_vec(),
            self.store.quotes().to_vec(),
        ) {
            Ok(value) => value,
            Err(_) => return TerminationExecutionPlanResultV1::rejected(),
        };
        self.store = next;
        TerminationExecutionPlanResultV1::created(candidate, record)
    }

    /// 准备一次结算，不修改工作流或任何宿主 owner。
    ///
    /// 返回 `APPLIED` 时载荷仍处于候选状态；外层必须在同一候选事务中提交
    /// [`TerminationSettlementHostEffectsV1`] 并调用 [`Self::commit_prepared_settlement`]。
    /// 新结算提交账本时若账本报告精确重放而终止快照尚无该条目，外层必须丢弃候选并
    /// 返回恢复需求；若账本以相同身份拒绝冲突，外层必须返回幂等冲突。
    pub fn prepare_settlement(
        &self,
        command: &TerminationSettlementCommandV1,
        event: Option<&CompanyTerminationEventV1>,
        input: &TerminationSettlementInputV1,
    ) -> TerminationSettlementProposalV1 {
        if command.recompute_hash().ok().as_deref() != Some(command.command_hash()) {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::InvalidCommand,
                ),
            );
        }
        if let Some(entry) = self.settlement_entry(command.idempotency_key()) {
            if entry.command() != command {
                return TerminationSettlementProposalV1::failed(
                    TerminationSettlementResultV1::conflict(),
                );
            }
            return self.replay_settlement(command, entry, input);
        }
        if command.expected_generation_id() != input.generation_id {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::StaleGeneration,
                ),
            );
        }
        let Some(company) = input.company.as_ref() else {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::CompanyUnavailable,
                ),
            );
        };
        if company.lifecycle != TerminationInstrumentLifecycleV1::DelistPending || company.listed {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::IllegalLifecycle,
                ),
            );
        }
        if company.state_hash != command.expected_company_state_hash() {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::CompanyStateMismatch,
                ),
            );
        }
        let Some(plan) = self.execution_plan(command.plan_id()).cloned() else {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::PlanUnavailable,
                ),
            );
        };
        if plan.status() != TerminationExecutionPlanStatusV1::Issued
            || plan.recompute_hash().ok().as_deref() != Some(plan.plan_hash())
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::PlanNotIssued,
                ),
            );
        }
        let Some(record) = self
            .price_record(plan.termination_price_record_id())
            .cloned()
        else {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::PriceRecordMismatch,
                ),
            );
        };
        if record.status() != TerminationPriceStatusV1::Certified
            || record.recompute_hash().ok().as_deref() != Some(record.record_hash())
            || plan.record_hash() != record.record_hash()
            || plan.termination_event_id() != record.termination_event_id()
            || plan.instrument_id() != record.instrument_id()
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::PriceRecordMismatch,
                ),
            );
        }
        let Some(event) = event else {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::TerminationEventUnavailable,
                ),
            );
        };
        if event.event_id() != plan.termination_event_id() {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::TerminationEventMismatch,
                ),
            );
        }
        if event.company_id() != command.company_id()
            || event.instrument_id() != plan.instrument_id()
            || event.event_id() != plan.termination_event_id()
            || event.recompute_event_hash().ok().as_deref() != Some(event.event_hash())
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::TerminationEventMismatch,
                ),
            );
        }
        let Some(quote) = self.liquidity_quote(command.quote_id()).cloned() else {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::TerminationQuoteMismatch,
                ),
            );
        };
        if quote.recompute_hash().ok().as_deref() != Some(quote.quote_hash())
            || command.quote_hash() != quote.quote_hash()
            || quote.plan_id() != plan.plan_id()
            || quote.plan_hash() != plan.plan_hash()
            || quote.account_id() != command.account_id()
            || quote.instrument_id() != command.instrument_id()
            || quote.termination_event_id() != event.event_id()
            || quote.termination_event_hash() != event.event_hash()
            || quote.termination_price_record_id() != record.record_id()
            || quote.record_series_id() != record.record_series_id()
            || quote.record_version() != record.record_version()
            || quote.record_hash() != record.record_hash()
            || quote.game_day() != record.game_day()
            || quote.collection_end_game_day() != record.collection_end_game_day()
            || quote.sample_window_hash() != record.sample_window_hash()
            || quote.record_state_generation() != record.state_generation()
            || quote.fee_policy_hash() != plan.fee_policy_hash()
            || quote.fee_policy_version() != plan.fee_policy_version()
            || quote.settlement_fee_rate() != plan.settlement_fee_rate()
            || quote.fixed_fee() != plan.fixed_fee()
            || quote.explicit_termination_haircut() != plan.explicit_termination_haircut()
            || quote.settlement_mode() != plan.settlement_mode()
            || quote.budget_policy_version() != plan.settlement_queue_policy_version()
            || quote.budget_policy_hash() != plan.settlement_budget_policy_hash()
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::TerminationQuoteMismatch,
                ),
            );
        }
        let Some(clock) = input.market_clock.as_ref() else {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::StaleMarketClock,
                ),
            );
        };
        if clock.market_evidence_hash != command.expected_market_evidence_hash()
            || clock.market_evidence_hash != quote.market_evidence_hash()
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::StaleMarketClock,
                ),
            );
        }
        if !quote.usable_at(clock.tick)
            || quote.status() != TerminationLiquidityQuoteStatusV1::Certified
            || quote.state_generation() != command.state_generation()
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::StaleTerminationQuote,
                ),
            );
        }
        if command.settlement_game_day() != clock.day_id
            || quote.settlement_game_day() != command.settlement_game_day()
            || command.settlement_game_day() < event.game_day()
            || command.settlement_game_day() < plan.game_day()
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::SettlementDayMismatch,
                ),
            );
        }
        let Some(mark) = input.mark.as_ref() else {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::StaleMarketClock,
                ),
            );
        };
        if mark.instrument_id != plan.instrument_id()
            || clock.mark_quote_hash(mark.instrument_id()) != Some(mark.mark_quote_hash())
            || mark.snapshot_state_version != command.state_generation()
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::StaleMarketClock,
                ),
            );
        }
        if input.active_orders {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::ActiveOrders,
                ),
            );
        }
        match self.settle_locked(
            command, &plan, &quote, &record, event, clock, company, input,
        ) {
            Ok(proposal) => proposal,
            Err(SettlementBuildFailure::Overflow) => {
                TerminationSettlementProposalV1::failed(TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::Overflow,
                ))
            }
            Err(SettlementBuildFailure::InvalidCommand) => {
                TerminationSettlementProposalV1::failed(TerminationSettlementResultV1::rejected(
                    TerminationSettlementReasonCodeV1::InvalidCommand,
                ))
            }
        }
    }

    /// 在接受外层原子提交的候选后发布终止域新快照。
    pub fn commit_prepared_settlement(
        &mut self,
        proposal: TerminationSettlementProposalV1,
    ) -> Result<TerminationSettlementResultV1, SettlementError> {
        let effects = proposal.host_effects.ok_or_else(|| {
            SettlementError::new("only an applied settlement proposal can be committed")
        })?;
        if proposal.result.status() != TerminationSettlementStatusV1::Applied {
            return Err(SettlementError::new(
                "settlement proposal status is not applied",
            ));
        }
        if effects.base_store_hash != self.store.state_hash() {
            return Err(SettlementError::new(
                "settlement proposal base snapshot is stale",
            ));
        }
        let batch = proposal
            .batch
            .ok_or_else(|| SettlementError::new("settlement proposal has no batch"))?;
        let cashflow = proposal
            .cashflow
            .ok_or_else(|| SettlementError::new("settlement proposal has no cashflow"))?;
        let queue = proposal
            .queue
            .ok_or_else(|| SettlementError::new("settlement proposal has no queue"))?;
        if self
            .settlement_entry(effects.command.idempotency_key())
            .is_some()
        {
            return Err(SettlementError::new(
                "settlement identity is already committed",
            ));
        }
        let mut entries = self.store.settlement_entries().to_vec();
        entries.push(TerminationStoreSettlementEntryV1::new(
            effects.command,
            proposal.result.clone(),
        ));
        let mut queues = self.store.queues().to_vec();
        if let Some(index) = queues.iter().position(|existing| {
            existing.plan().plan_id() == queue.plan().plan_id()
                && existing.account_id() == queue.account_id()
        }) {
            queues[index] = queue;
        } else {
            queues.push(queue);
        }
        let mut batches = self.store.batches().to_vec();
        batches.push(batch);
        let mut cashflows = self.store.cashflows().to_vec();
        cashflows.push(cashflow);
        let next = TerminationStoreSnapshotV1::new(
            self.store.price_records().to_vec(),
            self.store.plans().to_vec(),
            entries,
            queues,
            batches,
            cashflows,
            self.store.quotes().to_vec(),
        )?;
        self.store = next;
        Ok(proposal.result)
    }

    fn settlement_entry(
        &self,
        idempotency_key: &str,
    ) -> Option<&TerminationStoreSettlementEntryV1> {
        self.store
            .settlement_entries()
            .iter()
            .find(|entry| entry.command().idempotency_key() == idempotency_key)
    }

    fn replay_settlement(
        &self,
        command: &TerminationSettlementCommandV1,
        entry: &TerminationStoreSettlementEntryV1,
        input: &TerminationSettlementInputV1,
    ) -> TerminationSettlementProposalV1 {
        if entry.result().status() != TerminationSettlementStatusV1::Applied {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::recovery_required(
                    "settlement=incomplete-journal".to_owned(),
                )
                .unwrap_or_else(|_| TerminationSettlementResultV1::conflict()),
            );
        }
        let (Some(batch_id), Some(cashflow_id), Some(queue_id)) = (
            entry.result().batch_id(),
            entry.result().cashflow_id(),
            entry.result().queue_id(),
        ) else {
            return recovery_proposal("settlement=incomplete-journal");
        };
        let Some(batch) = self
            .store
            .batches()
            .iter()
            .find(|value| value.batch_id() == batch_id)
            .cloned()
        else {
            return recovery_proposal("settlement=incomplete-journal");
        };
        let Some(cashflow) = self
            .store
            .cashflows()
            .iter()
            .find(|value| value.cashflow_id() == cashflow_id)
            .cloned()
        else {
            return recovery_proposal("settlement=incomplete-journal");
        };
        let Some(queue) = self
            .store
            .queues()
            .iter()
            .find(|value| value.queue_id() == queue_id)
            .cloned()
        else {
            return recovery_proposal("settlement=incomplete-journal");
        };
        if batch.account_id() != command.account_id()
            || batch.plan().plan_id() != command.plan_id()
            || batch.quote_id() != command.quote_id()
            || batch.quote_hash() != command.quote_hash()
            || cashflow.account_id() != command.account_id()
            || cashflow.plan_id() != command.plan_id()
            || cashflow.quote_id() != command.quote_id()
            || cashflow.quote_hash() != command.quote_hash()
            || cashflow.settlement_game_day() != command.settlement_game_day()
            || queue.account_id() != command.account_id()
            || queue.plan().plan_id() != command.plan_id()
            || batch.recompute_hash_for_validation().ok().as_deref() != Some(batch.batch_hash())
            || cashflow
                .recompute_payload_hash_for_validation()
                .ok()
                .as_deref()
                != Some(cashflow.cashflow_payload_hash())
            || queue.recompute_hash().ok().as_deref() != Some(queue.queue_hash())
        {
            return TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::conflict(),
            );
        }
        if input.ledger_transaction.as_ref() != Some(cashflow.ledger_transaction()) {
            return recovery_proposal("settlement=journal-ledger-or-lot-conflict");
        }
        let position_hash_matches = input.positions.recomputed_payload_hash().ok().as_deref()
            == Some(input.positions.payload_hash());
        if input.positions.account_id() != command.account_id()
            || input.positions.version() != cashflow.after_position_version()
            || input.positions.payload_hash() != cashflow.after_position_hash()
            || !position_hash_matches
        {
            return recovery_proposal("settlement=journal-ledger-or-lot-conflict");
        }
        if self
            .execution_queue(command.plan_id(), command.account_id())
            .cloned()
            .as_ref()
            != Some(&queue)
        {
            return recovery_proposal("settlement=queue-evidence-mismatch");
        }
        TerminationSettlementProposalV1::replayed(batch, cashflow, queue)
    }

    #[allow(clippy::too_many_arguments)]
    fn settle_locked(
        &self,
        command: &TerminationSettlementCommandV1,
        plan: &TerminationExecutionPlanV1,
        quote: &TerminationLiquidityQuoteV1,
        record: &TerminationPriceRecordV1,
        event: &CompanyTerminationEventV1,
        clock: &TerminationMarketClockV1,
        company: &TerminationCompanyStateV1,
        input: &TerminationSettlementInputV1,
    ) -> Result<TerminationSettlementProposalV1, SettlementBuildFailure> {
        if input.positions.account_id() != command.account_id()
            || input.positions.recomputed_payload_hash().ok().as_deref()
                != Some(input.positions.payload_hash())
        {
            return Ok(rejected_proposal(
                TerminationSettlementReasonCodeV1::PositionEvidenceMismatch,
            ));
        }
        let before_version = input.positions.version();
        let before_hash = input.positions.payload_hash();
        let committed_lots = input.positions.lots();
        let mut instrument_lots = committed_lots
            .iter()
            .filter(|lot| lot.instrument_id() == plan.instrument_id())
            .cloned()
            .collect::<Vec<_>>();
        instrument_lots.sort_by(compare_fifo_lots);
        let total_quantity = total_lot_quantity(&instrument_lots)?;
        if total_quantity <= 0 {
            return Ok(rejected_proposal(
                TerminationSettlementReasonCodeV1::NoPosition,
            ));
        }
        let existing_queue = self.execution_queue(plan.plan_id(), command.account_id());
        if let Some(queue) = existing_queue {
            if queue.plan().plan_id() != plan.plan_id()
                || queue.plan().plan_hash() != plan.plan_hash()
                || queue.record_hash() != record.record_hash()
                || queue.remaining_quantity().units() != total_quantity
            {
                return Ok(rejected_proposal(
                    TerminationSettlementReasonCodeV1::QueueMismatch,
                ));
            }
        }
        let mut daily_consumed = Money::zero();
        for previous in self.store.cashflows().iter().filter(|cashflow| {
            cashflow.plan_id() == plan.plan_id() && cashflow.account_id() == command.account_id()
        }) {
            if previous.settlement_game_day() != command.settlement_game_day()
                || previous.net_cashflow().minor_units() <= 0
            {
                continue;
            }
            if previous.quote_id() != quote.quote_id()
                || previous.quote_hash() != quote.quote_hash()
                || previous
                    .recompute_payload_hash_for_validation()
                    .ok()
                    .as_deref()
                    != Some(previous.cashflow_payload_hash())
            {
                return Ok(rejected_proposal(
                    TerminationSettlementReasonCodeV1::TerminationQuoteMismatch,
                ));
            }
            daily_consumed = checked_money_add(daily_consumed, previous.gross_notional())?;
        }
        if daily_consumed > quote.remaining_daily_notional() {
            return Ok(rejected_proposal(
                TerminationSettlementReasonCodeV1::TerminationQuoteMismatch,
            ));
        }
        let effective_daily_remaining =
            checked_money_sub(quote.remaining_daily_notional(), daily_consumed)?;
        if input.cash_account.evidence_status != TerminationCashEvidenceStatusV1::Match
            || input.cash_account.ledger_version != input.cash_account.current_ledger_version
        {
            return Ok(rejected_proposal(
                TerminationSettlementReasonCodeV1::CashEvidenceMismatch,
            ));
        }
        let remaining =
            existing_queue.map_or(total_quantity, |queue| queue.remaining_quantity().units());
        let batch_sequence =
            existing_queue.map_or(1, TerminationExecutionQueueV1::next_batch_sequence);
        if batch_sequence == 0 || batch_sequence > i32::MAX as u32 {
            return Err(SettlementBuildFailure::Overflow);
        }
        let next_batch_sequence = batch_sequence
            .checked_add(1)
            .ok_or(SettlementBuildFailure::Overflow)?;
        if next_batch_sequence > i32::MAX as u32 {
            return Err(SettlementBuildFailure::Overflow);
        }
        let reference_price = record
            .certified_median()
            .ok_or(SettlementBuildFailure::Overflow)?;
        let full_net = batch_net_cashflow(
            remaining,
            reference_price,
            plan.fixed_fee(),
            plan.settlement_fee_rate(),
            plan.explicit_termination_haircut(),
        )?;
        let batch_quantity = if full_net < 0 {
            remaining
        } else {
            let price = reference_price.raw();
            let budget_by_batch = quote
                .notional_budget()
                .minor_units()
                .checked_div(price)
                .ok_or(SettlementBuildFailure::Overflow)?;
            let budget_by_day = effective_daily_remaining
                .minor_units()
                .checked_div(price)
                .ok_or(SettlementBuildFailure::Overflow)?;
            let budget_quantity = remaining.min(budget_by_batch.min(budget_by_day));
            let minimum_quantity = minimum_nonnegative_batch_quantity(
                remaining,
                reference_price,
                plan.fixed_fee(),
                plan.settlement_fee_rate(),
                plan.explicit_termination_haircut(),
            )?;
            if minimum_quantity > 0 && budget_quantity >= minimum_quantity {
                budget_quantity
            } else {
                0
            }
        };
        if batch_quantity <= 0 {
            return Ok(TerminationSettlementProposalV1::failed(
                TerminationSettlementResultV1::deferred(
                    TerminationSettlementReasonCodeV1::NoLiquidity,
                ),
            ));
        }
        let batch_notional = checked_mul_i64(batch_quantity, reference_price.raw())?;
        let haircut = ratio_half_away(
            batch_notional,
            plan.explicit_termination_haircut().minor_units(),
            HAIRCUT_DENOMINATOR,
        )?;
        let gross = checked_sub_i64(batch_notional, haircut)?;
        if gross <= 0 {
            return Err(SettlementBuildFailure::InvalidCommand);
        }
        let fee = termination_fee(gross, plan.fixed_fee(), plan.settlement_fee_rate())?;
        let net_cashflow = checked_sub_i64(gross, fee.minor_units())?;
        let (cash_decrease, debt_increase) = if net_cashflow < 0 {
            let obligation = net_cashflow
                .checked_neg()
                .ok_or(SettlementBuildFailure::Overflow)?;
            let paid = input.cash_account.cash_free.minor_units().min(obligation);
            (
                Money::from_minor_units(paid),
                Money::from_minor_units(checked_sub_i64(obligation, paid)?),
            )
        } else {
            (Money::zero(), Money::zero())
        };
        let consumed = consume_fifo(&instrument_lots, batch_quantity)?;
        let next_lots = replace_instrument_lots(
            committed_lots,
            plan.instrument_id(),
            consumed.remaining_lots,
        );
        let after_version = before_version
            .checked_add(1)
            .filter(|value| *value <= i64::MAX as u64)
            .ok_or(SettlementBuildFailure::Overflow)?;
        let after_hash =
            termination_position_payload_hash(command.account_id(), after_version, &next_lots)
                .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let next_position_account = TerminationPositionAccountV1::new(
            command.account_id().to_owned(),
            after_version,
            after_hash.clone(),
            next_lots,
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let settled_total = existing_queue.map_or(0, |queue| queue.settled_quantity().units());
        let settled_total = checked_add_i64(settled_total, batch_quantity)?;
        let pre_settlement_remaining = existing_queue.map_or(total_quantity, |queue| {
            queue.pre_settlement_remaining().units()
        });
        let remaining_after = checked_sub_i64(pre_settlement_remaining, settled_total)?;
        if remaining_after < 0 {
            return Err(SettlementBuildFailure::Overflow);
        }
        let queue_id = derived_id(
            QUEUE_ID_DOMAIN,
            &format!("{}|{}", plan.plan_id(), command.account_id()),
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let queue_status = if remaining_after == 0 {
            TerminationQueueStatusV1::Settled
        } else {
            TerminationQueueStatusV1::PartiallySettled
        };
        let plan_ref = plan
            .reference()
            .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let queue = TerminationExecutionQueueV1::new(
            queue_id,
            plan_ref.clone(),
            command.account_id().to_owned(),
            record,
            command.state_generation(),
            command.state_generation(),
            to_quantity(pre_settlement_remaining)?,
            to_quantity(settled_total)?,
            to_quantity(remaining_after)?,
            next_batch_sequence,
            batch_sequence,
            Some(quote.quote_id().to_owned()),
            queue_status,
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let identity_hash = termination_batch_identity_hash(&TerminationBatchIdentityPartsV1 {
            plan_id: plan.plan_id(),
            plan_hash: plan.plan_hash(),
            account_id: command.account_id(),
            batch_sequence,
            record_id: record.record_id(),
            record_series_id: record.record_series_id(),
            record_version: record.record_version(),
            record_hash: record.record_hash(),
            game_day: record.game_day(),
            collection_end_game_day: record.collection_end_game_day(),
            sample_window_hash: record.sample_window_hash(),
            record_state_generation: record.state_generation(),
            state_generation: command.state_generation(),
            market_evidence_hash: clock.market_evidence_hash(),
        })
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let cashflow_suffix = format!("{identity_hash}|v{CASHFLOW_VERSION}");
        let cashflow_id = derived_id(CASHFLOW_ID_DOMAIN, &cashflow_suffix)
            .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let ledger_transaction_id = derived_id(LEDGER_TRANSACTION_ID_DOMAIN, &cashflow_suffix)
            .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let postings = build_postings(
            plan,
            &identity_hash,
            batch_quantity,
            Money::from_minor_units(gross),
            consumed.carrying_amount,
            fee,
            cash_decrease,
            debt_increase,
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let ledger_transaction = LedgerTransaction::new(
            ledger_transaction_id.clone(),
            command.account_id().to_owned(),
            ledger_transaction_id.clone(),
            clock.tick(),
            LedgerTransactionKind::TerminationSettlement,
            LedgerStatus::Committed,
            Some(event.event_id().to_owned()),
            Some(format!(
                "sector_bourse.termination-batch/{identity_hash}/v{CASHFLOW_VERSION}"
            )),
            Some(identity_hash.clone()),
            Some(CASHFLOW_VERSION),
            postings,
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let quote_ref = TerminationCashflowQuoteRefV1::from_quote(quote)
            .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let cashflow = TerminationSettlementCashflowV1::new(
            cashflow_id.clone(),
            cashflow_id,
            identity_hash.clone(),
            &plan_ref,
            record,
            &quote_ref,
            command.account_id().to_owned(),
            batch_sequence,
            CASHFLOW_VERSION,
            command.settlement_game_day(),
            command.state_generation(),
            to_quantity(batch_quantity)?,
            reference_price,
            Money::from_minor_units(batch_notional),
            Money::from_minor_units(haircut),
            Money::from_minor_units(gross),
            consumed.carrying_amount,
            fee,
            cash_decrease,
            debt_increase,
            before_version,
            before_hash.to_owned(),
            after_version,
            after_hash,
            ledger_transaction.clone(),
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let batch_id = derived_id(
            BATCH_ID_DOMAIN,
            &format!(
                "{}|{}|{}",
                plan.plan_id(),
                command.account_id(),
                batch_sequence
            ),
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let batch_quote_ref = TerminationBatchQuoteRefV1::from_quote(quote)
            .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let batch = TerminationExecutionBatchV1::new(
            batch_id.clone(),
            plan_ref,
            batch_quote_ref,
            command.account_id().to_owned(),
            batch_sequence,
            command.settlement_game_day(),
            command.state_generation(),
            clock.market_evidence_hash().to_owned(),
            identity_hash,
            to_quantity(batch_quantity)?,
            Money::from_minor_units(batch_notional),
            reference_price,
            CASHFLOW_VERSION,
            cashflow.cashflow_payload_hash().to_owned(),
            cashflow.cashflow_id().to_owned(),
            ledger_transaction_id,
            batch_id,
            super::TerminationExecutionBatchStatusV1::Committed,
        )
        .map_err(|_| SettlementBuildFailure::InvalidCommand)?;
        let company_settlement = if remaining_after == 0 && !input.other_accounts_have_long_position
        {
            Some(
                TerminationCompanySettlementV1::new(
                    command.company_id().to_owned(),
                    company.state_hash.clone(),
                    cashflow.cashflow_id().to_owned(),
                    cashflow.cashflow_payload_hash().to_owned(),
                    command.settlement_game_day(),
                )
                .map_err(|_| SettlementBuildFailure::InvalidCommand)?,
            )
        } else {
            None
        };
        Ok(TerminationSettlementProposalV1::prepared(
            self.store.state_hash().to_owned(),
            command.clone(),
            batch,
            cashflow,
            queue,
            ledger_transaction,
            next_position_account,
            company_settlement,
        ))
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum SettlementBuildFailure {
    Overflow,
    InvalidCommand,
}

struct ConsumedFifo {
    remaining_lots: Vec<TerminationPositionLotV1>,
    carrying_amount: Money,
}

fn rejected_proposal(reason: TerminationSettlementReasonCodeV1) -> TerminationSettlementProposalV1 {
    TerminationSettlementProposalV1::failed(TerminationSettlementResultV1::rejected(reason))
}

fn recovery_proposal(evidence: &str) -> TerminationSettlementProposalV1 {
    TerminationSettlementProposalV1::failed(
        TerminationSettlementResultV1::recovery_required(evidence.to_owned())
            .unwrap_or_else(|_| TerminationSettlementResultV1::conflict()),
    )
}

fn compare_fifo_lots(
    left: &TerminationPositionLotV1,
    right: &TerminationPositionLotV1,
) -> std::cmp::Ordering {
    left.opened_tick
        .cmp(&right.opened_tick)
        .then_with(|| left.lot_id.cmp(&right.lot_id))
        .then_with(|| left.source_fill_id.cmp(&right.source_fill_id))
}

fn total_lot_quantity(lots: &[TerminationPositionLotV1]) -> Result<i64, SettlementBuildFailure> {
    let mut total = 0_i64;
    for lot in lots {
        let quantity =
            i64::try_from(lot.signed_quantity()).map_err(|_| SettlementBuildFailure::Overflow)?;
        total = total
            .checked_add(quantity)
            .ok_or(SettlementBuildFailure::Overflow)?;
    }
    Ok(total)
}

fn consume_fifo(
    lots: &[TerminationPositionLotV1],
    quantity: i64,
) -> Result<ConsumedFifo, SettlementBuildFailure> {
    if quantity <= 0 {
        return Err(SettlementBuildFailure::InvalidCommand);
    }
    let mut left = quantity;
    let mut remaining = Vec::new();
    let mut carrying = Money::zero();
    for lot in lots {
        if left == 0 {
            remaining.push(lot.clone());
            continue;
        }
        let lot_quantity =
            i64::try_from(lot.signed_quantity()).map_err(|_| SettlementBuildFailure::Overflow)?;
        let consumed = left.min(lot_quantity);
        let lot_carrying = checked_mul_i64(consumed, lot.cost_per_unit.minor_units())?;
        carrying = checked_money_add(carrying, Money::from_minor_units(lot_carrying))?;
        let rest = checked_sub_i64(lot_quantity, consumed)?;
        if rest > 0 {
            remaining.push(
                lot.with_quantity(rest as u64)
                    .map_err(|_| SettlementBuildFailure::InvalidCommand)?,
            );
        }
        left = checked_sub_i64(left, consumed)?;
    }
    if left != 0 {
        return Err(SettlementBuildFailure::InvalidCommand);
    }
    Ok(ConsumedFifo {
        remaining_lots: remaining,
        carrying_amount: carrying,
    })
}

fn replace_instrument_lots(
    committed_lots: &[TerminationPositionLotV1],
    instrument_id: &str,
    replacement: Vec<TerminationPositionLotV1>,
) -> Vec<TerminationPositionLotV1> {
    let mut result = committed_lots
        .iter()
        .filter(|lot| lot.instrument_id() != instrument_id)
        .cloned()
        .collect::<Vec<_>>();
    result.extend(replacement);
    result.sort_by(compare_fifo_lots);
    result
}

fn batch_net_cashflow(
    quantity: i64,
    reference_price: Price,
    fixed_fee: Money,
    fee_rate: RatePpm,
    haircut: RateBps,
) -> Result<i64, SettlementBuildFailure> {
    let notional = checked_mul_i64(quantity, reference_price.raw())?;
    let haircut_amount = ratio_half_away(notional, haircut.minor_units(), HAIRCUT_DENOMINATOR)?;
    let gross = checked_sub_i64(notional, haircut_amount)?;
    let fee = termination_fee(gross, fixed_fee, fee_rate)?;
    checked_sub_i64(gross, fee.minor_units())
}

fn minimum_nonnegative_batch_quantity(
    maximum: i64,
    reference_price: Price,
    fixed_fee: Money,
    fee_rate: RatePpm,
    haircut: RateBps,
) -> Result<i64, SettlementBuildFailure> {
    if maximum <= 0
        || batch_net_cashflow(maximum, reference_price, fixed_fee, fee_rate, haircut)? < 0
    {
        return Ok(0);
    }
    let mut low = 1_i64;
    let mut high = maximum;
    while low < high {
        let distance = high
            .checked_sub(low)
            .ok_or(SettlementBuildFailure::Overflow)?;
        let half = distance
            .checked_div(2)
            .ok_or(SettlementBuildFailure::Overflow)?;
        let middle = low
            .checked_add(half)
            .ok_or(SettlementBuildFailure::Overflow)?;
        if batch_net_cashflow(middle, reference_price, fixed_fee, fee_rate, haircut)? < 0 {
            low = middle
                .checked_add(1)
                .ok_or(SettlementBuildFailure::Overflow)?;
        } else {
            high = middle;
        }
    }
    Ok(low)
}

fn termination_fee(
    gross: i64,
    fixed_fee: Money,
    rate: RatePpm,
) -> Result<Money, SettlementBuildFailure> {
    let product = i128::from(gross)
        .checked_mul(i128::from(rate.ppm()))
        .ok_or(SettlementBuildFailure::Overflow)?;
    let proportional = if product == 0 {
        0_i128
    } else {
        let denominator = i128::from(RATE_PPM_UNIT_DENOMINATOR);
        product
            .checked_add(999_999_i128)
            .ok_or(SettlementBuildFailure::Overflow)?
            .checked_div(denominator)
            .ok_or(SettlementBuildFailure::Overflow)?
    };
    let proportional = i64::try_from(proportional).map_err(|_| SettlementBuildFailure::Overflow)?;
    checked_money_add(fixed_fee, Money::from_minor_units(proportional))
}

fn ratio_half_away(
    value: i64,
    numerator: i64,
    denominator: i64,
) -> Result<i64, SettlementBuildFailure> {
    if value < 0 || numerator < 0 || denominator <= 0 {
        return Err(SettlementBuildFailure::InvalidCommand);
    }
    let product = i128::from(value)
        .checked_mul(i128::from(numerator))
        .ok_or(SettlementBuildFailure::Overflow)?;
    let denominator = i128::from(denominator);
    let mut quotient = product
        .checked_div(denominator)
        .ok_or(SettlementBuildFailure::Overflow)?;
    let remainder = product
        .checked_rem(denominator)
        .ok_or(SettlementBuildFailure::Overflow)?;
    if remainder
        .checked_mul(2)
        .ok_or(SettlementBuildFailure::Overflow)?
        >= denominator
    {
        quotient = quotient
            .checked_add(1)
            .ok_or(SettlementBuildFailure::Overflow)?;
    }
    i64::try_from(quotient).map_err(|_| SettlementBuildFailure::Overflow)
}

fn checked_mul_i64(left: i64, right: i64) -> Result<i64, SettlementBuildFailure> {
    left.checked_mul(right)
        .ok_or(SettlementBuildFailure::Overflow)
}

fn checked_add_i64(left: i64, right: i64) -> Result<i64, SettlementBuildFailure> {
    left.checked_add(right)
        .ok_or(SettlementBuildFailure::Overflow)
}

fn checked_sub_i64(left: i64, right: i64) -> Result<i64, SettlementBuildFailure> {
    left.checked_sub(right)
        .ok_or(SettlementBuildFailure::Overflow)
}

fn checked_money_add(left: Money, right: Money) -> Result<Money, SettlementBuildFailure> {
    left.checked_add(right)
        .map_err(|_| SettlementBuildFailure::Overflow)
}

fn checked_money_sub(left: Money, right: Money) -> Result<Money, SettlementBuildFailure> {
    left.checked_sub(right)
        .map_err(|_| SettlementBuildFailure::Overflow)
}

fn to_quantity(value: i64) -> Result<Quantity, SettlementBuildFailure> {
    Quantity::from_units(value).map_err(|_| SettlementBuildFailure::Overflow)
}

#[allow(clippy::too_many_arguments)]
fn build_postings(
    plan: &TerminationExecutionPlanV1,
    identity_hash: &str,
    quantity: i64,
    gross: Money,
    carrying: Money,
    fee: Money,
    cash_decrease: Money,
    debt_increase: Money,
) -> Result<Vec<LedgerPosting>, SettlementError> {
    let mut postings = Vec::new();
    if fee.minor_units() > 0 {
        postings.push(termination_posting(
            AccountCode::FeeExpense,
            fee,
            Money::zero(),
            plan.instrument_id(),
            None,
            identity_hash,
            "npc-termination-fee",
        )?);
    }
    postings.push(termination_posting(
        AccountCode::LongPosition,
        Money::zero(),
        carrying,
        plan.instrument_id(),
        Some(quantity),
        identity_hash,
        "npc-termination-position",
    )?);
    let net = gross
        .checked_sub(fee)
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    if net.minor_units() > 0 {
        postings.push(termination_posting(
            AccountCode::CashFree,
            net,
            Money::zero(),
            plan.instrument_id(),
            None,
            identity_hash,
            "npc-termination-cash",
        )?);
    } else if cash_decrease.minor_units() > 0 {
        postings.push(termination_posting(
            AccountCode::CashFree,
            Money::zero(),
            cash_decrease,
            plan.instrument_id(),
            None,
            identity_hash,
            "npc-termination-cash",
        )?);
    }
    if debt_increase.minor_units() > 0 {
        postings.push(termination_posting(
            AccountCode::Debt,
            Money::zero(),
            debt_increase,
            plan.instrument_id(),
            None,
            identity_hash,
            "npc-termination-debt",
        )?);
    }
    if gross.minor_units() > carrying.minor_units() {
        let gain = gross
            .checked_sub(carrying)
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        postings.push(termination_posting(
            AccountCode::RealizedPnl,
            Money::zero(),
            gain,
            plan.instrument_id(),
            None,
            identity_hash,
            "npc-termination-pnl",
        )?);
    } else if gross.minor_units() < carrying.minor_units() {
        let loss = carrying
            .checked_sub(gross)
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        postings.push(termination_posting(
            AccountCode::RealizedPnl,
            loss,
            Money::zero(),
            plan.instrument_id(),
            None,
            identity_hash,
            "npc-termination-pnl",
        )?);
    }
    Ok(postings)
}

#[allow(clippy::too_many_arguments)]
fn termination_posting(
    account_code: AccountCode,
    debit: Money,
    credit: Money,
    instrument_id: &str,
    quantity: Option<i64>,
    identity_hash: &str,
    memo_key: &str,
) -> Result<LedgerPosting, SettlementError> {
    LedgerPosting::new(
        account_code,
        debit,
        credit,
        Some(instrument_id.to_owned()),
        quantity,
        Some(identity_hash.to_owned()),
        Some(CASHFLOW_VERSION),
        Some(memo_key.to_owned()),
    )
    .map_err(|failure| SettlementError::new(failure.to_string()))
}
