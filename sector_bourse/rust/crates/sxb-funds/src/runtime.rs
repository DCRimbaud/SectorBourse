//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-funds/src/runtime.rs
//! Crate：sxb-funds
//!
//! 职责：
//!   在现有基金状态书之上协调服务时钟、固定双产品、官方 NAV 发布游标、批量确认、
//!   结算意图准备、终止和订单状态集合，供后续 live runtime/ABI 适配层复用。
//!
//! 边界与不变量：
//!   不复制 `FundBook`/`FundOrder` 状态机；不读取游戏、文件、UI 或 JNI；不直接写账本；
//!   NAV 只能来自调用方提供的认证观测；服务 tick/日不得倒退；无 NAV 时保持等待。
//!
//! 已知风险：
//!   运行时写操作当前通过候选 owner 复制保证失败原子性，订单规模增长后需要性能基准；
//!   外部认证来源和真实账本提交仍由上游适配器负责，不能由本层推断成功。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00
//! SXB-RUST-FILE-HEADER:END
//!
//! 固定双产品基金运行时 owner。
//!
//! 本层在 `FundBookV1` 之上协调服务时钟、官方 NAV 发布游标、窗口确认、结算意图和终止，
//! 不复制订单或 NAV 状态机。所有基金业务状态仍由现有 `FundBookV1`、`FundOrderV1` 和
//! `OfficialNavSnapshotV1` 持有；本层只增加固定产品、服务日推进和运行时规范状态。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use std::collections::{BTreeMap, BTreeSet};

use sxb_types::Price;

use crate::book::{
    FundBookV1, FundMutationV1, FundOrderMutationV1, FundSettlementPreparationV1,
    FundTerminationMutationV1,
};
use crate::model::{
    arithmetic, canonical_writer, hash_optional_long, hash_text, hash_unsigned, require_hash,
    require_identifier, require_non_negative_tick, FundDefinitionV1, FundKindV1, FundNavSourceV1,
    OfficialNavSnapshotV1, COMPOSITE_INDEX_FUND_ID, FUND_SCHEMA_VERSION, MONEY_MARKET_FUND_ID,
};
use crate::order::{FundOrderRequestV1, FundOrderStatusV1, FundOrderV1};
use crate::{FundError, FundErrorCodeV1};

/// 运行时 owner 快照 schema。
pub const FUND_RUNTIME_SCHEMA_VERSION: u32 = 1;
const RUNTIME_SNAPSHOT_MAX_BYTES: usize = 64 * 1024 * 1024;

/// 单基金官方 NAV 发布游标。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundNavCursorV1 {
    fund_id: String,
    last_cutoff_tick: i64,
    last_published_tick: i64,
    last_snapshot_id: String,
    last_snapshot_hash: String,
    cursor_hash: String,
}

impl FundNavCursorV1 {
    fn new(fund_id: String, snapshot: &OfficialNavSnapshotV1) -> Result<Self, FundError> {
        let mut value = Self {
            fund_id: require_identifier(fund_id, "navCursor.fundId", 128)?,
            last_cutoff_tick: snapshot.nav_cutoff_tick(),
            last_published_tick: snapshot.published_tick(),
            last_snapshot_id: snapshot.snapshot_id().to_owned(),
            last_snapshot_hash: snapshot.snapshot_hash().to_owned(),
            cursor_hash: String::new(),
        };
        value.cursor_hash = value.compute_hash()?;
        value.validate()?;
        Ok(value)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        fund_id: String,
        last_cutoff_tick: i64,
        last_published_tick: i64,
        last_snapshot_id: String,
        last_snapshot_hash: String,
        cursor_hash: String,
    ) -> Result<Self, FundError> {
        let value = Self {
            fund_id: require_identifier(fund_id, "navCursor.fundId", 128)?,
            last_cutoff_tick,
            last_published_tick,
            last_snapshot_id: require_identifier(
                last_snapshot_id,
                "navCursor.lastSnapshotId",
                160,
            )?,
            last_snapshot_hash: require_hash(last_snapshot_hash, "navCursor.lastSnapshotHash")?,
            cursor_hash: require_hash(cursor_hash, "navCursor.cursorHash")?,
        };
        value.validate()?;
        if value.cursor_hash != value.compute_hash()? {
            return Err(invalid_runtime("NAV cursor hash mismatch"));
        }
        Ok(value)
    }

    /// 返回基金身份。
    #[must_use]
    pub fn fund_id(&self) -> &str {
        &self.fund_id
    }

    /// 返回最后 NAV cutoff。
    #[must_use]
    pub const fn last_cutoff_tick(&self) -> i64 {
        self.last_cutoff_tick
    }

    /// 返回最后认证发布 tick。
    #[must_use]
    pub const fn last_published_tick(&self) -> i64 {
        self.last_published_tick
    }

    /// 返回最后快照身份。
    #[must_use]
    pub fn last_snapshot_id(&self) -> &str {
        &self.last_snapshot_id
    }

    /// 返回最后快照规范哈希。
    #[must_use]
    pub fn last_snapshot_hash(&self) -> &str {
        &self.last_snapshot_hash
    }

    /// 返回游标规范哈希。
    #[must_use]
    pub fn cursor_hash(&self) -> &str {
        &self.cursor_hash
    }

    fn validate(&self) -> Result<(), FundError> {
        require_identifier(self.fund_id.clone(), "navCursor.fundId", 128)?;
        require_non_negative_tick(self.last_cutoff_tick, "navCursor.lastCutoffTick")?;
        require_non_negative_tick(self.last_published_tick, "navCursor.lastPublishedTick")?;
        if self.last_published_tick < self.last_cutoff_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "navCursor.lastPublishedTick",
                "NAV publication cannot precede its cutoff",
            ));
        }
        require_identifier(
            self.last_snapshot_id.clone(),
            "navCursor.lastSnapshotId",
            160,
        )?;
        require_hash(
            self.last_snapshot_hash.clone(),
            "navCursor.lastSnapshotHash",
        )?;
        require_hash(self.cursor_hash.clone(), "navCursor.cursorHash")?;
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_NAV_CURSOR_V1")?;
        hash_text(&mut writer, "fundId", &self.fund_id)?;
        hash_optional_long(&mut writer, "lastCutoffTick", Some(self.last_cutoff_tick))?;
        hash_optional_long(
            &mut writer,
            "lastPublishedTick",
            Some(self.last_published_tick),
        )?;
        hash_text(&mut writer, "lastSnapshotId", &self.last_snapshot_id)?;
        hash_text(&mut writer, "lastSnapshotHash", &self.last_snapshot_hash)?;
        Ok(writer.finish_hex())
    }
}

/// 服务推进后按订单状态汇总的确定性集合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundServiceAdvanceV1 {
    previous_tick: Option<i64>,
    current_tick: i64,
    service_day: u64,
    waiting_nav: Vec<String>,
    queued: Vec<String>,
    confirmed: Vec<String>,
    pending_settlement: Vec<String>,
    settled: Vec<String>,
    cancelled: Vec<String>,
    rejected: Vec<String>,
    newly_confirmed: Vec<String>,
    newly_pending_settlement: Vec<String>,
}

impl FundServiceAdvanceV1 {
    /// 返回推进前服务 tick。
    #[must_use]
    pub const fn previous_tick(&self) -> Option<i64> {
        self.previous_tick
    }

    /// 返回推进后服务 tick。
    #[must_use]
    pub const fn current_tick(&self) -> i64 {
        self.current_tick
    }

    /// 返回推进后游戏日。
    #[must_use]
    pub const fn service_day(&self) -> u64 {
        self.service_day
    }

    /// 返回等待官方 NAV 的订单。
    #[must_use]
    pub fn waiting_nav(&self) -> &[String] {
        &self.waiting_nav
    }

    /// 返回额度不足而排队的订单。
    #[must_use]
    pub fn queued(&self) -> &[String] {
        &self.queued
    }

    /// 返回已按固定 NAV 确认、尚未准备结算的订单。
    #[must_use]
    pub fn confirmed(&self) -> &[String] {
        &self.confirmed
    }

    /// 返回已产生外部账本结算意图、等待账本提交的订单。
    #[must_use]
    pub fn pending_settlement(&self) -> &[String] {
        &self.pending_settlement
    }

    /// 返回已经由外部账本回报完成的订单。
    #[must_use]
    pub fn settled(&self) -> &[String] {
        &self.settled
    }

    /// 返回已取消订单。
    #[must_use]
    pub fn cancelled(&self) -> &[String] {
        &self.cancelled
    }

    /// 返回确认时拒绝订单。
    #[must_use]
    pub fn rejected(&self) -> &[String] {
        &self.rejected
    }

    /// 返回本次推进中首次确认的订单。
    #[must_use]
    pub fn newly_confirmed(&self) -> &[String] {
        &self.newly_confirmed
    }

    /// 返回本次推进中首次准备结算意图的订单。
    #[must_use]
    pub fn newly_pending_settlement(&self) -> &[String] {
        &self.newly_pending_settlement
    }
}

/// 固定指数基金/货币基金运行时 owner。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundRuntimeOwnerV1 {
    schema_version: u32,
    runtime_id: String,
    book: FundBookV1,
    service_tick: Option<i64>,
    service_day: Option<u64>,
    nav_cursors: BTreeMap<String, FundNavCursorV1>,
    state_hash: String,
}

impl FundRuntimeOwnerV1 {
    /// 用两个固定产品定义创建运行时。
    pub fn new(
        runtime_id: String,
        composite_index_definition: FundDefinitionV1,
        money_market_definition: FundDefinitionV1,
    ) -> Result<Self, FundError> {
        validate_definition(
            &composite_index_definition,
            COMPOSITE_INDEX_FUND_ID,
            FundKindV1::CompositeIndex,
        )?;
        validate_definition(
            &money_market_definition,
            MONEY_MARKET_FUND_ID,
            FundKindV1::MoneyMarket,
        )?;
        let mut book = FundBookV1::empty()?;
        book.register_fund(composite_index_definition)?;
        book.register_fund(money_market_definition)?;
        let mut value = Self {
            schema_version: FUND_RUNTIME_SCHEMA_VERSION,
            runtime_id: require_identifier(runtime_id, "runtimeId", 128)?,
            book,
            service_tick: None,
            service_day: None,
            nav_cursors: BTreeMap::new(),
            state_hash: String::new(),
        };
        value.state_hash = value.compute_state_hash()?;
        value.validate()?;
        Ok(value)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        schema_version: u32,
        runtime_id: String,
        book: FundBookV1,
        service_tick: Option<i64>,
        service_day: Option<u64>,
        nav_cursors: BTreeMap<String, FundNavCursorV1>,
        state_hash: String,
    ) -> Result<Self, FundError> {
        if schema_version != FUND_RUNTIME_SCHEMA_VERSION {
            return Err(FundError::new(
                FundErrorCodeV1::UnsupportedVersion,
                "fundRuntime.schemaVersion",
                "unsupported fund runtime snapshot schema",
            ));
        }
        let value = Self {
            schema_version,
            runtime_id: require_identifier(runtime_id, "runtimeId", 128)?,
            book,
            service_tick,
            service_day,
            nav_cursors,
            state_hash: require_hash(state_hash, "fundRuntime.stateHash")?,
        };
        value.validate()?;
        Ok(value)
    }

    /// 返回运行时 schema。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回运行时身份。
    #[must_use]
    pub fn runtime_id(&self) -> &str {
        &self.runtime_id
    }

    /// 返回只读基金状态书。
    #[must_use]
    pub const fn book(&self) -> &FundBookV1 {
        &self.book
    }

    /// 返回当前服务 tick。
    #[must_use]
    pub const fn service_tick(&self) -> Option<i64> {
        self.service_tick
    }

    /// 返回当前服务日。
    #[must_use]
    pub const fn service_day(&self) -> Option<u64> {
        self.service_day
    }

    /// 返回基金 NAV 发布游标。
    #[must_use]
    pub fn nav_cursor(&self, fund_id: &str) -> Option<&FundNavCursorV1> {
        self.nav_cursors.get(fund_id)
    }

    /// 返回全部 NAV 游标。
    #[must_use]
    pub const fn nav_cursors(&self) -> &BTreeMap<String, FundNavCursorV1> {
        &self.nav_cursors
    }

    /// 返回运行时规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 推进服务 tick/日，并处理所有已到期且可安全推进的基金动作。
    pub fn advance_to(
        &mut self,
        service_tick: i64,
        service_day: u64,
    ) -> Result<FundServiceAdvanceV1, FundError> {
        require_non_negative_tick(service_tick, "serviceTick")?;
        validate_service_progress(
            self.service_tick,
            self.service_day,
            service_tick,
            service_day,
        )?;
        let previous_tick = self.service_tick;
        let mut candidate = self.clone();
        candidate.service_tick = Some(service_tick);
        candidate.service_day = Some(service_day);
        let mut newly_confirmed = Vec::new();
        let mut newly_pending_settlement = Vec::new();
        process_due_windows(&mut candidate.book, service_tick, &mut newly_confirmed)?;
        process_due_settlements(
            &mut candidate.book,
            service_tick,
            &mut newly_pending_settlement,
        )?;
        *self = finalize(candidate)?;
        Ok(status_advance(
            previous_tick,
            service_tick,
            service_day,
            &self.book,
            newly_confirmed,
            newly_pending_settlement,
        ))
    }

    /// 发布调用方提供的认证官方 NAV，并更新每只基金的发布游标。
    pub fn publish_nav(
        &mut self,
        fund_id: &str,
        cutoff_tick: i64,
        published_tick: i64,
        nav: Price,
        source: FundNavSourceV1,
        source_version: String,
    ) -> Result<FundMutationV1<OfficialNavSnapshotV1>, FundError> {
        let service_tick = self.require_service_tick()?;
        if published_tick > service_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "publishedTick",
                "official NAV cannot be published after the current service tick",
            ));
        }
        let mut candidate = self.clone();
        let mutation = candidate.book.publish_nav(
            fund_id,
            cutoff_tick,
            published_tick,
            nav,
            source,
            source_version,
        )?;
        if mutation.outcome() == crate::FundMutationOutcomeV1::Replayed {
            return Ok(mutation);
        }
        let snapshot = mutation.value();
        if let Some(cursor) = candidate.nav_cursors.get(fund_id) {
            if cutoff_tick <= cursor.last_cutoff_tick()
                || published_tick < cursor.last_published_tick()
            {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidTime,
                    "navCursor",
                    "new official NAV must advance its fund cutoff and never move publication time backward",
                ));
            }
        }
        candidate.nav_cursors.insert(
            fund_id.to_owned(),
            FundNavCursorV1::new(fund_id.to_owned(), snapshot)?,
        );
        *self = finalize(candidate)?;
        Ok(mutation)
    }

    /// 在当前服务 tick 提交独立基金订单。
    pub fn submit_order(
        &mut self,
        account_id: String,
        fund_id: &str,
        client_request_id: String,
        request: FundOrderRequestV1,
    ) -> Result<FundOrderMutationV1, FundError> {
        let service_tick = self.require_service_tick()?;
        let mut candidate = self.clone();
        let mutation = candidate.book.submit_order(
            account_id,
            fund_id,
            client_request_id,
            request,
            service_tick,
        )?;
        *self = finalize(candidate)?;
        Ok(mutation)
    }

    /// 在当前服务 tick 准备指定订单的账本结算意图。
    pub fn prepare_settlement(
        &mut self,
        order_id: &str,
    ) -> Result<FundSettlementPreparationV1, FundError> {
        let service_tick = self.require_service_tick()?;
        let mut candidate = self.clone();
        let result = candidate.book.prepare_settlement(order_id, service_tick)?;
        *self = finalize(candidate)?;
        Ok(result)
    }

    /// 外部账本提交成功后回报交易身份。
    pub fn acknowledge_settlement(
        &mut self,
        order_id: &str,
        ledger_transaction_id: String,
    ) -> Result<FundOrderMutationV1, FundError> {
        let service_tick = self.require_service_tick()?;
        let mut candidate = self.clone();
        let result =
            candidate
                .book
                .mark_order_settled(order_id, ledger_transaction_id, service_tick)?;
        *self = finalize(candidate)?;
        Ok(result)
    }

    /// 在当前服务 tick 取消确认前订单。
    pub fn cancel_order(
        &mut self,
        order_id: &str,
        reason_code: String,
    ) -> Result<FundOrderMutationV1, FundError> {
        let service_tick = self.require_service_tick()?;
        let mut candidate = self.clone();
        let result = candidate
            .book
            .cancel_order(order_id, reason_code, service_tick)?;
        *self = finalize(candidate)?;
        Ok(result)
    }

    /// 在当前服务 tick 开始基金终止。
    pub fn begin_termination(
        &mut self,
        fund_id: &str,
        termination_id: String,
    ) -> Result<crate::FundRuntimeMutationV1, FundError> {
        let service_tick = self.require_service_tick()?;
        let mut candidate = self.clone();
        let result = candidate
            .book
            .begin_termination(fund_id, termination_id, service_tick)?;
        *self = finalize(candidate)?;
        Ok(result)
    }

    /// 在当前服务 tick 完成基金终止。
    pub fn complete_termination(
        &mut self,
        fund_id: &str,
        termination_id: &str,
        final_nav_snapshot_id: &str,
    ) -> Result<FundTerminationMutationV1, FundError> {
        let service_tick = self.require_service_tick()?;
        let mut candidate = self.clone();
        let result = candidate.book.complete_termination(
            fund_id,
            termination_id,
            final_nav_snapshot_id,
            service_tick,
        )?;
        *self = finalize(candidate)?;
        Ok(result)
    }

    pub(crate) fn validate(&self) -> Result<(), FundError> {
        if self.schema_version != FUND_RUNTIME_SCHEMA_VERSION {
            return Err(FundError::new(
                FundErrorCodeV1::UnsupportedVersion,
                "fundRuntime.schemaVersion",
                "unsupported fund runtime state schema",
            ));
        }
        require_identifier(self.runtime_id.clone(), "runtimeId", 128)?;
        self.book.validate()?;
        validate_fixed_book(&self.book)?;
        if self.service_tick.is_some() != self.service_day.is_some() {
            return Err(invalid_runtime(
                "service tick and service day must be present together",
            ));
        }
        if let Some(tick) = self.service_tick {
            require_non_negative_tick(tick, "serviceTick")?;
        }
        validate_nav_history_and_cursors(&self.book, &self.nav_cursors, self.service_tick)?;
        if self.compute_state_hash()? != self.state_hash {
            return Err(invalid_runtime("fund runtime state hash mismatch"));
        }
        Ok(())
    }

    pub(crate) fn snapshot_size_limit() -> usize {
        RUNTIME_SNAPSHOT_MAX_BYTES
    }

    pub(crate) fn compute_state_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_RUNTIME_OWNER_V1")?;
        hash_unsigned(&mut writer, "schemaVersion", self.schema_version)?;
        hash_text(&mut writer, "runtimeId", &self.runtime_id)?;
        hash_optional_long(&mut writer, "serviceTick", self.service_tick)?;
        hash_optional_long(
            &mut writer,
            "serviceDay",
            self.service_day
                .map(|value| i64::try_from(value).map_err(|_| arithmetic("fundRuntime.serviceDay")))
                .transpose()?,
        )?;
        hash_text(&mut writer, "bookStateHash", self.book.state_hash())?;
        for (fund_id, cursor) in &self.nav_cursors {
            if fund_id != cursor.fund_id() {
                return Err(invalid_runtime(
                    "NAV cursor map key does not match its value",
                ));
            }
            hash_text(&mut writer, "navCursorFundId", fund_id)?;
            hash_text(&mut writer, "navCursorHash", cursor.cursor_hash())?;
        }
        Ok(writer.finish_hex())
    }

    fn require_service_tick(&self) -> Result<i64, FundError> {
        self.service_tick.ok_or_else(|| {
            FundError::new(
                FundErrorCodeV1::InvalidState,
                "serviceTick",
                "service clock must be initialized before fund actions",
            )
        })
    }
}

fn finalize(mut candidate: FundRuntimeOwnerV1) -> Result<FundRuntimeOwnerV1, FundError> {
    candidate.state_hash = candidate.compute_state_hash()?;
    candidate.validate()?;
    Ok(candidate)
}

fn validate_definition(
    definition: &FundDefinitionV1,
    expected_id: &str,
    expected_kind: FundKindV1,
) -> Result<(), FundError> {
    if definition.fund_id() != expected_id || definition.fund_kind() != expected_kind {
        return Err(FundError::new(
            FundErrorCodeV1::Conflict,
            "fundDefinition",
            "runtime requires the fixed Stage 5 composite-index and money-market identities",
        ));
    }
    if definition.schema_version() != FUND_SCHEMA_VERSION
        || definition.recompute_hash()? != definition.definition_hash()
    {
        return Err(invalid_runtime(
            "fixed fund definition schema or hash is invalid",
        ));
    }
    Ok(())
}

fn validate_fixed_book(book: &FundBookV1) -> Result<(), FundError> {
    if book.definitions().len() != 2
        || !book.definitions().contains_key(COMPOSITE_INDEX_FUND_ID)
        || !book.definitions().contains_key(MONEY_MARKET_FUND_ID)
    {
        return Err(FundError::new(
            FundErrorCodeV1::Conflict,
            "fundBook.definitions",
            "runtime owner must contain exactly the two fixed Stage 5 products",
        ));
    }
    let index = book
        .definition(COMPOSITE_INDEX_FUND_ID)
        .ok_or_else(|| invalid_runtime("composite index fund definition is missing"))?;
    let money = book
        .definition(MONEY_MARKET_FUND_ID)
        .ok_or_else(|| invalid_runtime("money market fund definition is missing"))?;
    validate_definition(index, COMPOSITE_INDEX_FUND_ID, FundKindV1::CompositeIndex)?;
    validate_definition(money, MONEY_MARKET_FUND_ID, FundKindV1::MoneyMarket)?;
    Ok(())
}

fn validate_service_progress(
    previous_tick: Option<i64>,
    previous_day: Option<u64>,
    current_tick: i64,
    current_day: u64,
) -> Result<(), FundError> {
    require_non_negative_tick(current_tick, "serviceTick")?;
    if previous_tick.is_some_and(|tick| current_tick < tick) {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidTime,
            "serviceTick",
            "service tick cannot move backward",
        ));
    }
    if previous_day.is_some_and(|day| current_day < day) {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidTime,
            "serviceDay",
            "service day cannot move backward",
        ));
    }
    if previous_tick == Some(current_tick) && previous_day != Some(current_day) {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidTime,
            "serviceDay",
            "service day cannot change without advancing the service tick",
        ));
    }
    Ok(())
}

fn validate_nav_history_and_cursors(
    book: &FundBookV1,
    cursors: &BTreeMap<String, FundNavCursorV1>,
    service_tick: Option<i64>,
) -> Result<(), FundError> {
    let allowed = [COMPOSITE_INDEX_FUND_ID, MONEY_MARKET_FUND_ID];
    if cursors
        .keys()
        .any(|fund_id| !allowed.contains(&fund_id.as_str()))
    {
        return Err(invalid_runtime(
            "NAV cursor references a product outside the fixed runtime set",
        ));
    }
    for fund_id in allowed {
        let history = book
            .nav_snapshots(fund_id)
            .ok_or_else(|| invalid_runtime("fixed fund NAV history is missing"))?;
        let mut previous_cutoff: Option<i64> = None;
        let mut previous_published: Option<i64> = None;
        for (cutoff, snapshot) in history {
            if let Some(previous) = previous_cutoff {
                if *cutoff <= previous {
                    return Err(invalid_runtime(
                        "official NAV cutoffs are not strictly increasing",
                    ));
                }
            }
            if previous_published.is_some_and(|tick| snapshot.published_tick() < tick) {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidTime,
                    "officialNavHistory",
                    "official NAV publication time moved backward",
                ));
            }
            if service_tick.is_some_and(|tick| snapshot.published_tick() > tick) {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidTime,
                    "officialNavHistory",
                    "official NAV publication is newer than the service clock",
                ));
            }
            previous_cutoff = Some(*cutoff);
            previous_published = Some(snapshot.published_tick());
        }
        let cursor = cursors.get(fund_id);
        match (history.last_key_value(), cursor) {
            (None, None) => {}
            (Some((_, snapshot)), Some(cursor)) => {
                if cursor.last_cutoff_tick() != snapshot.nav_cutoff_tick()
                    || cursor.last_published_tick() != snapshot.published_tick()
                    || cursor.last_snapshot_id() != snapshot.snapshot_id()
                    || cursor.last_snapshot_hash() != snapshot.snapshot_hash()
                    || cursor.cursor_hash() != cursor.compute_hash()?
                {
                    return Err(invalid_runtime(
                        "NAV cursor does not match the latest official snapshot",
                    ));
                }
            }
            _ => {
                return Err(invalid_runtime(
                    "NAV cursor and official snapshot history do not close",
                ));
            }
        }
    }
    Ok(())
}

fn process_due_windows(
    book: &mut FundBookV1,
    service_tick: i64,
    newly_confirmed: &mut Vec<String>,
) -> Result<(), FundError> {
    let mut due = BTreeSet::new();
    for order in book.orders().values() {
        if matches!(
            order.status(),
            FundOrderStatusV1::WindowAccepted
                | FundOrderStatusV1::NavPending
                | FundOrderStatusV1::Queued
        ) && service_tick >= order.confirmation_tick()
        {
            due.insert((order.fund_id().to_owned(), order.nav_cutoff_tick()));
        }
    }
    for (fund_id, cutoff) in due {
        if let Some(snapshot) = book.nav_snapshot(&fund_id, cutoff) {
            if snapshot.published_tick() <= service_tick {
                let result = book.confirm_window(&fund_id, cutoff, service_tick)?;
                newly_confirmed.extend(result.confirmed_order_ids().iter().cloned());
            }
        } else {
            let _ = book.mark_window_nav_pending(&fund_id, cutoff, service_tick)?;
        }
    }
    Ok(())
}

fn process_due_settlements(
    book: &mut FundBookV1,
    service_tick: i64,
    newly_pending_settlement: &mut Vec<String>,
) -> Result<(), FundError> {
    let mut due = book
        .orders()
        .values()
        .filter(|order| {
            order.status() == FundOrderStatusV1::Confirmed
                && service_tick >= order.settlement_tick()
        })
        .map(|order| order.order_id().to_owned())
        .collect::<Vec<_>>();
    due.sort();
    for order_id in due {
        let result = book.prepare_settlement(&order_id, service_tick)?;
        if result.outcome() == crate::FundMutationOutcomeV1::Applied {
            newly_pending_settlement.push(order_id);
        }
    }
    Ok(())
}

fn status_advance(
    previous_tick: Option<i64>,
    current_tick: i64,
    service_day: u64,
    book: &FundBookV1,
    newly_confirmed: Vec<String>,
    newly_pending_settlement: Vec<String>,
) -> FundServiceAdvanceV1 {
    let mut waiting_nav = Vec::new();
    let mut queued = Vec::new();
    let mut confirmed = Vec::new();
    let mut pending_settlement = Vec::new();
    let mut settled = Vec::new();
    let mut cancelled = Vec::new();
    let mut rejected = Vec::new();
    let mut orders = book.orders().values().collect::<Vec<&FundOrderV1>>();
    orders.sort_by_key(|order| (order.submission_sequence(), order.order_id().to_owned()));
    for order in orders {
        let target = match order.status() {
            FundOrderStatusV1::WindowAccepted | FundOrderStatusV1::NavPending => {
                Some(&mut waiting_nav)
            }
            FundOrderStatusV1::Queued => Some(&mut queued),
            FundOrderStatusV1::Confirmed => Some(&mut confirmed),
            FundOrderStatusV1::SettlementPending => Some(&mut pending_settlement),
            FundOrderStatusV1::Settled => Some(&mut settled),
            FundOrderStatusV1::Cancelled => Some(&mut cancelled),
            FundOrderStatusV1::Rejected => Some(&mut rejected),
            FundOrderStatusV1::Submitted => None,
        };
        if let Some(target) = target {
            target.push(order.order_id().to_owned());
        }
    }
    FundServiceAdvanceV1 {
        previous_tick,
        current_tick,
        service_day,
        waiting_nav,
        queued,
        confirmed,
        pending_settlement,
        settled,
        cancelled,
        rejected,
        newly_confirmed,
        newly_pending_settlement,
    }
}

fn invalid_runtime(diagnostic: &'static str) -> FundError {
    FundError::new(FundErrorCodeV1::InvalidState, "fundRuntime", diagnostic)
}
