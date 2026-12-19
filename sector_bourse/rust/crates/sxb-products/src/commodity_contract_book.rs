//! 商品现金结算合约的持仓、保证金、日终认证 mark 和到期结算领域账本。
//!
//! 本模块不修改现金、账本、订单或 UI。开仓、平仓和到期只产生确定性现金流/保证金 intent。
//! 平仓采用 FIFO：按 `open_sequence + position_id` 从旧到新消耗 lot，不自动移仓。

use crate::commodity::{CommodityContractV1, CommodityKeyV1};
use crate::commodity_margin::{commodity_notional, CommodityMarginPolicyV1};
use crate::contract::CommodityContractPolicyV1;
use crate::{
    error, map_canonical, require_lower_identifier, require_non_negative_u64,
    require_visible_identifier, ProductErrorCode, ProductResult,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Money, Price, Quantity, RatePpm, RATE_PPM_UNIT_DENOMINATOR};

/// 单个 book 持有的最大未平仓 lot 数。
pub const MAX_COMMODITY_POSITIONS: usize = 65_536;
/// 单个 book 保留的最大现金流 intent 数。
pub const MAX_COMMODITY_INTENTS: usize = 65_536;
/// 单个 book 保留的最大命令回执数。
pub const MAX_COMMODITY_RECEIPTS: usize = 65_536;
/// 单个 book 保留的最大合约 mark 证据数。
pub const MAX_COMMODITY_MARKS: usize = 4_096;
/// 单个 book 保留的最大到期结算记录数。
pub const MAX_COMMODITY_EXPIRIES: usize = 4_096;

const COMMAND_HASH_DOMAIN: &str = "SXB_COMMODITY_CONTRACT_COMMAND_V1";
const INTENT_HASH_DOMAIN: &str = "SXB_COMMODITY_CONTRACT_INTENT_V1";
const MARK_HASH_DOMAIN: &str = "SXB_COMMODITY_SETTLEMENT_MARK_V1";
const BOOK_HASH_DOMAIN: &str = "SXB_COMMODITY_CONTRACT_BOOK_V1";

/// 商品合约持仓 book snapshot schema。
pub const COMMODITY_CONTRACT_BOOK_SCHEMA_VERSION: u32 = 1;
/// 商品合约持仓 book canonical encoding 版本。
pub const COMMODITY_CONTRACT_BOOK_CANONICAL_VERSION: u32 = 1;
/// 商品合约持仓 book 最大规范 JSON 字节数。
pub const MAX_COMMODITY_CONTRACT_BOOK_BYTES: usize = 64 * 1024 * 1024;

/// 商品仓位方向。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CommodityPositionSideV1 {
    /// 多头。
    Long,
    /// 空头。
    Short,
}

impl CommodityPositionSideV1 {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Long => "LONG",
            Self::Short => "SHORT",
        }
    }

    fn signed_pnl(self, entry: Price, exit: Price, gross_quantity: i64) -> ProductResult<Money> {
        let difference = match self {
            Self::Long => exit.raw().checked_sub(entry.raw()),
            Self::Short => entry.raw().checked_sub(exit.raw()),
        }
        .ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity realized PnL price difference overflow",
            )
        })?;
        checked_raw_product(difference, gross_quantity, "commodity realized PnL")
    }
}

/// 开仓或平仓现金流的稳定类型。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CommodityCashflowKindV1 {
    /// 新开仓。
    Open,
    /// 主动部分或全部平仓。
    Close,
    /// 到期现金结算。
    Expiry,
}

impl CommodityCashflowKindV1 {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Open => "OPEN",
            Self::Close => "CLOSE",
            Self::Expiry => "EXPIRY",
        }
    }
}

/// 写入或重放的稳定结果状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CommodityMutationStatusV1 {
    /// 新命令已应用到 book。
    Applied,
    /// 相同命令此前已处理。
    Replayed,
}

impl CommodityMutationStatusV1 {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Applied => "APPLIED",
            Self::Replayed => "REPLAYED",
        }
    }
}

/// 开仓命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityOpenCommandV1 {
    client_request_id: String,
    account_id: String,
    contract: CommodityContractV1,
    side: CommodityPositionSideV1,
    quantity: Quantity,
    entry_price: Price,
    game_day: u64,
    fee: Money,
    margin_reservation_id: String,
}

impl CommodityOpenCommandV1 {
    /// 创建开仓命令。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        client_request_id: String,
        account_id: String,
        contract: CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        entry_price: Price,
        game_day: u64,
        fee: Money,
        margin_reservation_id: String,
    ) -> ProductResult<Self> {
        if quantity.units() <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity open quantity must be positive",
            ));
        }
        if fee.is_negative() {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity open fee must be non-negative",
            ));
        }
        Ok(Self {
            client_request_id: require_visible_identifier(
                client_request_id,
                "clientRequestId",
                128,
            )?,
            account_id: require_lower_identifier(account_id, "accountId", 64)?,
            contract,
            side,
            quantity,
            entry_price,
            game_day: require_non_negative_u64(game_day, "gameDay")?,
            fee,
            margin_reservation_id: require_visible_identifier(
                margin_reservation_id,
                "marginReservationId",
                128,
            )?,
        })
    }

    /// 返回客户端请求身份。
    #[must_use]
    pub fn client_request_id(&self) -> &str {
        &self.client_request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回冻结合约定义。
    #[must_use]
    pub const fn contract(&self) -> &CommodityContractV1 {
        &self.contract
    }

    /// 返回方向。
    #[must_use]
    pub const fn side(&self) -> CommodityPositionSideV1 {
        self.side
    }

    /// 返回数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回开仓价格。
    #[must_use]
    pub const fn entry_price(&self) -> Price {
        self.entry_price
    }

    /// 返回开仓游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回开仓费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }

    /// 返回保证金预占引用。
    #[must_use]
    pub fn margin_reservation_id(&self) -> &str {
        &self.margin_reservation_id
    }
}

/// 主动平仓命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityCloseCommandV1 {
    client_request_id: String,
    account_id: String,
    contract: CommodityContractV1,
    side: CommodityPositionSideV1,
    quantity: Quantity,
    exit_price: Price,
    game_day: u64,
    fee: Money,
}

impl CommodityCloseCommandV1 {
    /// 创建主动平仓命令。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        client_request_id: String,
        account_id: String,
        contract: CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        exit_price: Price,
        game_day: u64,
        fee: Money,
    ) -> ProductResult<Self> {
        if quantity.units() <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity close quantity must be positive",
            ));
        }
        if fee.is_negative() {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity close fee must be non-negative",
            ));
        }
        Ok(Self {
            client_request_id: require_visible_identifier(
                client_request_id,
                "clientRequestId",
                128,
            )?,
            account_id: require_lower_identifier(account_id, "accountId", 64)?,
            contract,
            side,
            quantity,
            exit_price,
            game_day: require_non_negative_u64(game_day, "gameDay")?,
            fee,
        })
    }

    /// 返回客户端请求身份。
    #[must_use]
    pub fn client_request_id(&self) -> &str {
        &self.client_request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回冻结合约定义。
    #[must_use]
    pub const fn contract(&self) -> &CommodityContractV1 {
        &self.contract
    }

    /// 返回方向。
    #[must_use]
    pub const fn side(&self) -> CommodityPositionSideV1 {
        self.side
    }

    /// 返回数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回平仓价格。
    #[must_use]
    pub const fn exit_price(&self) -> Price {
        self.exit_price
    }

    /// 返回平仓游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回平仓费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }
}

/// 调用方提供的认证日终或最终结算 mark。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommoditySettlementMarkV1 {
    mark_id: String,
    contract: CommodityContractV1,
    game_day: u64,
    price: Price,
    certified_at_tick: u64,
    valid_until_tick: u64,
    source_id: String,
    source_hash: String,
    evidence_hash: String,
}

impl CommoditySettlementMarkV1 {
    /// 创建认证 mark。价格只能来自调用方提供的认证证据，不读取最后 tick 或随机值。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        mark_id: String,
        contract: CommodityContractV1,
        game_day: u64,
        price: Price,
        certified_at_tick: u64,
        valid_until_tick: u64,
        source_id: String,
        source_hash: String,
    ) -> ProductResult<Self> {
        let mark_id = require_visible_identifier(mark_id, "markId", 128)?;
        let game_day = require_non_negative_u64(game_day, "markGameDay")?;
        let certified_at_tick = require_non_negative_u64(certified_at_tick, "certifiedAtTick")?;
        let valid_until_tick = require_non_negative_u64(valid_until_tick, "validUntilTick")?;
        if valid_until_tick < certified_at_tick {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity mark validity ends before certification",
            ));
        }
        let source_id = require_visible_identifier(source_id, "sourceId", 128)?;
        let source_hash = require_sha256(source_hash, "sourceHash")?;
        let evidence_hash = compute_mark_hash(
            &mark_id,
            &contract,
            game_day,
            price,
            certified_at_tick,
            valid_until_tick,
            &source_id,
            &source_hash,
        )?;
        Ok(Self {
            mark_id,
            contract,
            game_day,
            price,
            certified_at_tick,
            valid_until_tick,
            source_id,
            source_hash,
            evidence_hash,
        })
    }

    /// 返回 mark 身份。
    #[must_use]
    pub fn mark_id(&self) -> &str {
        &self.mark_id
    }

    /// 返回对应冻结合约定义。
    #[must_use]
    pub const fn contract(&self) -> &CommodityContractV1 {
        &self.contract
    }

    /// 返回 mark 游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回认证价格。
    #[must_use]
    pub const fn price(&self) -> Price {
        self.price
    }

    /// 返回认证 tick。
    #[must_use]
    pub const fn certified_at_tick(&self) -> u64 {
        self.certified_at_tick
    }

    /// 返回认证有效截止 tick。
    #[must_use]
    pub const fn valid_until_tick(&self) -> u64 {
        self.valid_until_tick
    }

    /// 返回认证来源身份。
    #[must_use]
    pub fn source_id(&self) -> &str {
        &self.source_id
    }

    /// 返回认证来源哈希。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }

    /// 返回 mark 规范证据哈希。
    #[must_use]
    pub fn evidence_hash(&self) -> &str {
        &self.evidence_hash
    }
}

/// 日终 mark 命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityMarkToMarketCommandV1 {
    current_game_day: u64,
    current_tick: u64,
    mark: CommoditySettlementMarkV1,
}

impl CommodityMarkToMarketCommandV1 {
    /// 创建日终重估命令。
    pub fn new(
        current_game_day: u64,
        current_tick: u64,
        mark: CommoditySettlementMarkV1,
    ) -> ProductResult<Self> {
        Ok(Self {
            current_game_day: require_non_negative_u64(current_game_day, "currentGameDay")?,
            current_tick: require_non_negative_u64(current_tick, "currentTick")?,
            mark,
        })
    }

    /// 返回当前游戏日。
    #[must_use]
    pub const fn current_game_day(&self) -> u64 {
        self.current_game_day
    }

    /// 返回当前 tick。
    #[must_use]
    pub const fn current_tick(&self) -> u64 {
        self.current_tick
    }

    /// 返回认证 mark。
    #[must_use]
    pub const fn mark(&self) -> &CommoditySettlementMarkV1 {
        &self.mark
    }
}

/// 到期现金结算命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityExpireToCashCommandV1 {
    client_request_id: String,
    account_id: String,
    contract: CommodityContractV1,
    current_game_day: u64,
    current_tick: u64,
    final_mark: CommoditySettlementMarkV1,
}

impl CommodityExpireToCashCommandV1 {
    /// 创建到期现金结算命令。
    pub fn new(
        client_request_id: String,
        account_id: String,
        contract: CommodityContractV1,
        current_game_day: u64,
        current_tick: u64,
        final_mark: CommoditySettlementMarkV1,
    ) -> ProductResult<Self> {
        Ok(Self {
            client_request_id: require_visible_identifier(
                client_request_id,
                "clientRequestId",
                128,
            )?,
            account_id: require_lower_identifier(account_id, "accountId", 64)?,
            contract,
            current_game_day: require_non_negative_u64(current_game_day, "currentGameDay")?,
            current_tick: require_non_negative_u64(current_tick, "currentTick")?,
            final_mark,
        })
    }

    /// 返回客户端请求身份。
    #[must_use]
    pub fn client_request_id(&self) -> &str {
        &self.client_request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回到期合约。
    #[must_use]
    pub const fn contract(&self) -> &CommodityContractV1 {
        &self.contract
    }

    /// 返回当前游戏日。
    #[must_use]
    pub const fn current_game_day(&self) -> u64 {
        self.current_game_day
    }

    /// 返回当前 tick。
    #[must_use]
    pub const fn current_tick(&self) -> u64 {
        self.current_tick
    }

    /// 返回最终认证 mark。
    #[must_use]
    pub const fn final_mark(&self) -> &CommoditySettlementMarkV1 {
        &self.final_mark
    }
}

/// 仓位最近一次已提交 mark。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityPositionMarkV1 {
    mark_id: String,
    evidence_hash: String,
    game_day: u64,
    price: Price,
    unrealized_pnl: Money,
}

impl CommodityPositionMarkV1 {
    /// 返回 mark 身份。
    #[must_use]
    pub fn mark_id(&self) -> &str {
        &self.mark_id
    }

    /// 返回证据哈希。
    #[must_use]
    pub fn evidence_hash(&self) -> &str {
        &self.evidence_hash
    }

    /// 返回 mark 游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回 mark 价格。
    #[must_use]
    pub const fn price(&self) -> Price {
        self.price
    }

    /// 返回浮动盈亏。
    #[must_use]
    pub const fn unrealized_pnl(&self) -> Money {
        self.unrealized_pnl
    }
}

/// 一个未平仓 FIFO lot。合约字段在开仓时冻结，不跟随当前主力选择器变化。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityContractPositionV1 {
    position_id: String,
    account_id: String,
    contract: CommodityContractV1,
    side: CommodityPositionSideV1,
    quantity: Quantity,
    entry_price: Price,
    opened_game_day: u64,
    open_sequence: u64,
    initial_margin: Money,
    maintenance_margin: Money,
    margin_policy_id: String,
    margin_policy_hash: String,
    initial_margin_ppm: RatePpm,
    maintenance_margin_ppm: RatePpm,
    margin_reservation_id: String,
    open_intent_id: String,
    last_mark: Option<CommodityPositionMarkV1>,
}

impl CommodityContractPositionV1 {
    /// 返回稳定仓位身份。
    #[must_use]
    pub fn position_id(&self) -> &str {
        &self.position_id
    }

    /// 返回账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回冻结合约。
    #[must_use]
    pub const fn contract(&self) -> &CommodityContractV1 {
        &self.contract
    }

    /// 返回方向。
    #[must_use]
    pub const fn side(&self) -> CommodityPositionSideV1 {
        self.side
    }

    /// 返回剩余数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回开仓价格。
    #[must_use]
    pub const fn entry_price(&self) -> Price {
        self.entry_price
    }

    /// 返回开仓游戏日。
    #[must_use]
    pub const fn opened_game_day(&self) -> u64 {
        self.opened_game_day
    }

    /// 返回 FIFO 开仓序号。
    #[must_use]
    pub const fn open_sequence(&self) -> u64 {
        self.open_sequence
    }

    /// 返回初始保证金。
    #[must_use]
    pub const fn initial_margin(&self) -> Money {
        self.initial_margin
    }

    /// 返回维持保证金。
    #[must_use]
    pub const fn maintenance_margin(&self) -> Money {
        self.maintenance_margin
    }

    /// 返回保证金策略身份。
    #[must_use]
    pub fn margin_policy_id(&self) -> &str {
        &self.margin_policy_id
    }

    /// 返回保证金策略哈希。
    #[must_use]
    pub fn margin_policy_hash(&self) -> &str {
        &self.margin_policy_hash
    }

    /// 返回保证金预占引用。
    #[must_use]
    pub fn margin_reservation_id(&self) -> &str {
        &self.margin_reservation_id
    }

    /// 返回开仓 intent 身份。
    #[must_use]
    pub fn open_intent_id(&self) -> &str {
        &self.open_intent_id
    }

    /// 返回最近 mark。
    #[must_use]
    pub const fn last_mark(&self) -> Option<&CommodityPositionMarkV1> {
        self.last_mark.as_ref()
    }

    fn with_remaining(
        &self,
        remaining: Quantity,
        initial_margin: Money,
        maintenance_margin: Money,
    ) -> ProductResult<Self> {
        if remaining.units() <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "remaining commodity position quantity must be positive",
            ));
        }
        let mut next = self.clone();
        next.quantity = remaining;
        next.initial_margin = initial_margin;
        next.maintenance_margin = maintenance_margin;
        next.last_mark = None;
        Ok(next)
    }

    fn with_mark(&self, mark: &CommodityPositionMarkV1) -> Self {
        let mut next = self.clone();
        next.last_mark = Some(mark.clone());
        next
    }
}

/// 可由应用层转换为账本交易的确定性商品现金流 intent。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityCashflowIntentV1 {
    intent_id: String,
    ledger_business_key: String,
    kind: CommodityCashflowKindV1,
    account_id: String,
    contract_instrument_id: String,
    contract_series_id: String,
    commodity: CommodityKeyV1,
    side: CommodityPositionSideV1,
    quantity: Quantity,
    price: Price,
    game_day: u64,
    cash_delta: Money,
    margin_delta: Money,
    realized_pnl: Money,
    fee: Money,
    margin_policy_id: String,
    margin_policy_hash: String,
    position_ids: Vec<String>,
    command_hash: String,
    intent_hash: String,
}

impl CommodityCashflowIntentV1 {
    /// 返回 intent 身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }

    /// 返回账本业务键。
    #[must_use]
    pub fn ledger_business_key(&self) -> &str {
        &self.ledger_business_key
    }

    /// 返回现金流类型。
    #[must_use]
    pub const fn kind(&self) -> CommodityCashflowKindV1 {
        self.kind
    }

    /// 返回账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回冻结合约标的身份。
    #[must_use]
    pub fn contract_instrument_id(&self) -> &str {
        &self.contract_instrument_id
    }

    /// 返回冻结合约系列身份。
    #[must_use]
    pub fn contract_series_id(&self) -> &str {
        &self.contract_series_id
    }

    /// 返回商品身份。
    #[must_use]
    pub const fn commodity(&self) -> &CommodityKeyV1 {
        &self.commodity
    }

    /// 返回方向。
    #[must_use]
    pub const fn side(&self) -> CommodityPositionSideV1 {
        self.side
    }

    /// 返回数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回成交或结算价格。
    #[must_use]
    pub const fn price(&self) -> Price {
        self.price
    }

    /// 返回业务游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回有符号现金流。
    #[must_use]
    pub const fn cash_delta(&self) -> Money {
        self.cash_delta
    }

    /// 返回有符号保证金变化。
    #[must_use]
    pub const fn margin_delta(&self) -> Money {
        self.margin_delta
    }

    /// 返回已实现盈亏。
    #[must_use]
    pub const fn realized_pnl(&self) -> Money {
        self.realized_pnl
    }

    /// 返回费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }

    /// 返回保证金策略身份。
    #[must_use]
    pub fn margin_policy_id(&self) -> &str {
        &self.margin_policy_id
    }

    /// 返回保证金策略哈希。
    #[must_use]
    pub fn margin_policy_hash(&self) -> &str {
        &self.margin_policy_hash
    }

    /// 返回涉及的仓位身份。
    #[must_use]
    pub fn position_ids(&self) -> &[String] {
        &self.position_ids
    }

    /// 返回规范命令哈希。
    #[must_use]
    pub fn command_hash(&self) -> &str {
        &self.command_hash
    }

    /// 返回规范 intent 哈希。
    #[must_use]
    pub fn intent_hash(&self) -> &str {
        &self.intent_hash
    }
}

/// 开仓或平仓结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityTradeOutcomeV1 {
    status: CommodityMutationStatusV1,
    intent: CommodityCashflowIntentV1,
    affected_position_ids: Vec<String>,
}

impl CommodityTradeOutcomeV1 {
    /// 返回结果状态。
    #[must_use]
    pub const fn status(&self) -> CommodityMutationStatusV1 {
        self.status
    }

    /// 返回现金流 intent。
    #[must_use]
    pub const fn intent(&self) -> &CommodityCashflowIntentV1 {
        &self.intent
    }

    /// 返回受影响仓位。
    #[must_use]
    pub fn affected_position_ids(&self) -> &[String] {
        &self.affected_position_ids
    }
}

/// 日终 mark 结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityMarkOutcomeV1 {
    status: CommodityMutationStatusV1,
    marked_position_ids: Vec<String>,
    mark: CommoditySettlementMarkV1,
}

impl CommodityMarkOutcomeV1 {
    /// 返回结果状态。
    #[must_use]
    pub const fn status(&self) -> CommodityMutationStatusV1 {
        self.status
    }

    /// 返回受影响仓位。
    #[must_use]
    pub fn marked_position_ids(&self) -> &[String] {
        &self.marked_position_ids
    }

    /// 返回已提交 mark。
    #[must_use]
    pub const fn mark(&self) -> &CommoditySettlementMarkV1 {
        &self.mark
    }
}

/// 账户/合约的一次性到期现金结算记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityExpirySettlementV1 {
    settlement_id: String,
    command_hash: String,
    account_id: String,
    contract: CommodityContractV1,
    final_mark: CommoditySettlementMarkV1,
    game_day: u64,
    intents: Vec<CommodityCashflowIntentV1>,
    long_quantity: Quantity,
    short_quantity: Quantity,
    cash_delta: Money,
    margin_release: Money,
    realized_pnl: Money,
}

impl CommodityExpirySettlementV1 {
    /// 返回结算身份。
    #[must_use]
    pub fn settlement_id(&self) -> &str {
        &self.settlement_id
    }

    /// 返回账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回到期合约。
    #[must_use]
    pub const fn contract(&self) -> &CommodityContractV1 {
        &self.contract
    }

    /// 返回最终认证 mark。
    #[must_use]
    pub const fn final_mark(&self) -> &CommoditySettlementMarkV1 {
        &self.final_mark
    }

    /// 返回结算游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回每个方向最多一个现金流 intent。
    #[must_use]
    pub fn intents(&self) -> &[CommodityCashflowIntentV1] {
        &self.intents
    }

    /// 返回结算多头数量。
    #[must_use]
    pub const fn long_quantity(&self) -> Quantity {
        self.long_quantity
    }

    /// 返回结算空头数量。
    #[must_use]
    pub const fn short_quantity(&self) -> Quantity {
        self.short_quantity
    }

    /// 返回总现金流。
    #[must_use]
    pub const fn cash_delta(&self) -> Money {
        self.cash_delta
    }

    /// 返回总保证金释放。
    #[must_use]
    pub const fn margin_release(&self) -> Money {
        self.margin_release
    }

    /// 返回总已实现盈亏。
    #[must_use]
    pub const fn realized_pnl(&self) -> Money {
        self.realized_pnl
    }
}

/// 到期结算结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityExpiryOutcomeV1 {
    status: CommodityMutationStatusV1,
    settlement: CommodityExpirySettlementV1,
}

impl CommodityExpiryOutcomeV1 {
    /// 返回结果状态。
    #[must_use]
    pub const fn status(&self) -> CommodityMutationStatusV1 {
        self.status
    }

    /// 返回到期结算。
    #[must_use]
    pub const fn settlement(&self) -> &CommodityExpirySettlementV1 {
        &self.settlement
    }
}

/// 命令回执，用于跨读档精确重放。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityCommandReceiptV1 {
    kind: CommodityCashflowKindV1,
    account_id: String,
    client_request_id: String,
    request_key: String,
    command_hash: String,
    intent_id: String,
    intent: CommodityCashflowIntentV1,
    affected_position_ids: Vec<String>,
}

impl CommodityCommandReceiptV1 {
    /// 返回命令类型。
    #[must_use]
    pub const fn kind(&self) -> CommodityCashflowKindV1 {
        self.kind
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回客户端请求身份。
    #[must_use]
    pub fn client_request_id(&self) -> &str {
        &self.client_request_id
    }

    /// 返回规范化请求索引键。
    #[must_use]
    pub fn request_key(&self) -> &str {
        &self.request_key
    }

    /// 返回命令哈希。
    #[must_use]
    pub fn command_hash(&self) -> &str {
        &self.command_hash
    }

    /// 返回 intent 身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }
}

/// 商品现金结算合约持仓 book。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityContractBookV1 {
    positions: BTreeMap<String, CommodityContractPositionV1>,
    intents: BTreeMap<String, CommodityCashflowIntentV1>,
    receipts: BTreeMap<String, CommodityCommandReceiptV1>,
    marks: BTreeMap<String, CommoditySettlementMarkV1>,
    expiries: BTreeMap<String, CommodityExpirySettlementV1>,
    next_open_sequence: u64,
    current_game_day: u64,
    state_hash: String,
}

impl CommodityContractBookV1 {
    /// 创建空 book。
    pub fn empty() -> ProductResult<Self> {
        let mut book = Self {
            positions: BTreeMap::new(),
            intents: BTreeMap::new(),
            receipts: BTreeMap::new(),
            marks: BTreeMap::new(),
            expiries: BTreeMap::new(),
            next_open_sequence: 1,
            current_game_day: 0,
            state_hash: String::new(),
        };
        book.refresh_hash()?;
        Ok(book)
    }

    /// 返回全部仓位。
    #[must_use]
    pub const fn positions(&self) -> &BTreeMap<String, CommodityContractPositionV1> {
        &self.positions
    }

    /// 返回全部现金流 intent。
    #[must_use]
    pub const fn intents(&self) -> &BTreeMap<String, CommodityCashflowIntentV1> {
        &self.intents
    }

    /// 返回命令回执。
    #[must_use]
    pub const fn receipts(&self) -> &BTreeMap<String, CommodityCommandReceiptV1> {
        &self.receipts
    }

    /// 返回最近合约 mark。
    #[must_use]
    pub const fn marks(&self) -> &BTreeMap<String, CommoditySettlementMarkV1> {
        &self.marks
    }

    /// 返回到期结算记录。
    #[must_use]
    pub const fn expiries(&self) -> &BTreeMap<String, CommodityExpirySettlementV1> {
        &self.expiries
    }

    /// 返回下一 FIFO 开仓序号。
    #[must_use]
    pub const fn next_open_sequence(&self) -> u64 {
        self.next_open_sequence
    }

    /// 返回最近业务游戏日。
    #[must_use]
    pub const fn current_game_day(&self) -> u64 {
        self.current_game_day
    }

    /// 返回规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 应用新开仓命令。失败不会修改 book。
    pub fn open(
        &mut self,
        command: &CommodityOpenCommandV1,
        contract_policy: &CommodityContractPolicyV1,
        margin_policy: &CommodityMarginPolicyV1,
    ) -> ProductResult<CommodityTradeOutcomeV1> {
        let request_key = request_key("open", command.account_id(), command.client_request_id());
        let command_hash = hash_open_command(command)?;
        if let Some(receipt) = self.receipts.get(&request_key) {
            if receipt.command_hash != command_hash {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "commodity open request identity has a different payload",
                ));
            }
            return Ok(CommodityTradeOutcomeV1 {
                status: CommodityMutationStatusV1::Replayed,
                intent: receipt.intent.clone(),
                affected_position_ids: receipt.affected_position_ids.clone(),
            });
        }
        if command.game_day() < self.current_game_day {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity open game day regressed",
            ));
        }
        if command.contract().is_expired(command.game_day())
            || !command.contract().allows_new_position(command.game_day())
        {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity contract does not allow a new position on this day",
            ));
        }
        let expected_contract =
            contract_policy.current_contract(command.contract().commodity(), command.game_day())?;
        if expected_contract != *command.contract() {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "commodity open does not target the current contract",
            ));
        }
        if command.contract().margin_policy_id() != margin_policy.policy_id() {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "commodity contract margin policy does not match open policy",
            ));
        }
        if self.positions.values().any(|position| {
            position.account_id == command.account_id()
                && position.contract == *command.contract()
                && position.margin_policy_hash != margin_policy.policy_hash()
        }) {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "commodity contract account mixes different margin policy hashes",
            ));
        }
        if self.positions.len() >= MAX_COMMODITY_POSITIONS
            || self.intents.len() >= MAX_COMMODITY_INTENTS
            || self.receipts.len() >= MAX_COMMODITY_RECEIPTS
        {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity contract book collection limit reached",
            ));
        }
        let notional = commodity_notional(
            command.entry_price(),
            command.quantity(),
            command.contract().multiplier_units(),
        )?;
        let initial_margin = margin_policy.initial_margin(notional)?;
        let maintenance_margin = margin_policy.maintenance_margin(notional)?;
        let intent_id = format!("commodity-intent-{}", &command_hash[..32]);
        let position_id = format!("commodity-position-{}", &command_hash[..32]);
        let open_sequence = self.next_open_sequence;
        let position = CommodityContractPositionV1 {
            position_id: position_id.clone(),
            account_id: command.account_id().to_owned(),
            contract: command.contract().clone(),
            side: command.side(),
            quantity: command.quantity(),
            entry_price: command.entry_price(),
            opened_game_day: command.game_day(),
            open_sequence,
            initial_margin,
            maintenance_margin,
            margin_policy_id: margin_policy.policy_id().to_owned(),
            margin_policy_hash: margin_policy.policy_hash().to_owned(),
            initial_margin_ppm: margin_policy.initial_margin_ppm(),
            maintenance_margin_ppm: margin_policy.maintenance_margin_ppm(),
            margin_reservation_id: command.margin_reservation_id().to_owned(),
            open_intent_id: intent_id.clone(),
            last_mark: None,
        };
        let affected_position_ids = vec![position_id.clone()];
        let negative_fee = checked_neg(command.fee(), "commodity open fee")?;
        let intent = build_intent(
            intent_id,
            CommodityCashflowKindV1::Open,
            command.account_id(),
            command.contract(),
            command.side(),
            command.quantity(),
            command.entry_price(),
            command.game_day(),
            negative_fee,
            initial_margin,
            Money::zero(),
            command.fee(),
            margin_policy.policy_id(),
            margin_policy.policy_hash(),
            affected_position_ids.clone(),
            command_hash.clone(),
        )?;
        let receipt = CommodityCommandReceiptV1 {
            kind: CommodityCashflowKindV1::Open,
            account_id: command.account_id().to_owned(),
            client_request_id: command.client_request_id().to_owned(),
            request_key,
            command_hash,
            intent_id: intent.intent_id.clone(),
            intent: intent.clone(),
            affected_position_ids: affected_position_ids.clone(),
        };
        let mut candidate = self.clone();
        candidate
            .positions
            .insert(position.position_id.clone(), position);
        candidate
            .intents
            .insert(intent.intent_id.clone(), intent.clone());
        candidate
            .receipts
            .insert(receipt.request_key.clone(), receipt);
        candidate.next_open_sequence =
            candidate.next_open_sequence.checked_add(1).ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity open sequence overflow",
                )
            })?;
        candidate.current_game_day = candidate.current_game_day.max(command.game_day());
        candidate.refresh_hash()?;
        *self = candidate;
        Ok(CommodityTradeOutcomeV1 {
            status: CommodityMutationStatusV1::Applied,
            intent,
            affected_position_ids,
        })
    }

    /// 按 FIFO 应用主动平仓命令。失败不会修改 book。
    pub fn close(
        &mut self,
        command: &CommodityCloseCommandV1,
    ) -> ProductResult<CommodityTradeOutcomeV1> {
        let request_key = request_key("close", command.account_id(), command.client_request_id());
        let command_hash = hash_close_command(command)?;
        if let Some(receipt) = self.receipts.get(&request_key) {
            if receipt.command_hash != command_hash {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "commodity close request identity has a different payload",
                ));
            }
            return Ok(CommodityTradeOutcomeV1 {
                status: CommodityMutationStatusV1::Replayed,
                intent: receipt.intent.clone(),
                affected_position_ids: receipt.affected_position_ids.clone(),
            });
        }
        if command.game_day() < self.current_game_day {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity close game day regressed",
            ));
        }
        if command.contract().is_expired(command.game_day()) {
            return Err(error(
                ProductErrorCode::InvalidState,
                "expired commodity positions must use cash settlement",
            ));
        }
        let mut lots = self
            .positions
            .values()
            .filter(|position| {
                position.account_id == command.account_id()
                    && position.contract == *command.contract()
                    && position.side == command.side()
            })
            .cloned()
            .collect::<Vec<_>>();
        lots.sort_by(|left, right| {
            left.open_sequence
                .cmp(&right.open_sequence)
                .then_with(|| left.position_id.cmp(&right.position_id))
        });
        let available = lots.iter().try_fold(0_i64, |total, position| {
            total.checked_add(position.quantity.units()).ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity close available quantity overflow",
                )
            })
        })?;
        if available < command.quantity().units() {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity close quantity exceeds the account position",
            ));
        }
        let mut remaining_to_close = command.quantity().units();
        let mut realized = Money::zero();
        let mut margin_release = Money::zero();
        let mut affected = Vec::new();
        let mut candidate = self.clone();
        for position in lots {
            if remaining_to_close == 0 {
                break;
            }
            let close_units = remaining_to_close.min(position.quantity.units());
            let gross = checked_quantity_product(
                close_units,
                position.contract.multiplier_units().units(),
                "commodity close gross quantity",
            )?;
            let lot_pnl =
                position
                    .side
                    .signed_pnl(position.entry_price, command.exit_price(), gross)?;
            realized = realized.checked_add(lot_pnl).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity close realized PnL overflow",
                )
            })?;
            let remaining_units = position
                .quantity
                .units()
                .checked_sub(close_units)
                .ok_or_else(|| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "commodity close remaining quantity underflow",
                    )
                })?;
            let (next_initial, next_maintenance) = if remaining_units == 0 {
                (Money::zero(), Money::zero())
            } else {
                let remaining = quantity_from_units(remaining_units)?;
                let notional = commodity_notional(
                    position.entry_price,
                    remaining,
                    position.contract.multiplier_units(),
                )?;
                (
                    margin_amount(notional, position.initial_margin_ppm, true)?,
                    margin_amount(notional, position.maintenance_margin_ppm, false)?,
                )
            };
            let released = position
                .initial_margin
                .checked_sub(next_initial)
                .map_err(|_| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "commodity close margin release underflow",
                    )
                })?;
            margin_release = margin_release.checked_add(released).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity close margin release overflow",
                )
            })?;
            if remaining_units == 0 {
                candidate.positions.remove(&position.position_id);
            } else {
                let remaining = quantity_from_units(remaining_units)?;
                candidate.positions.insert(
                    position.position_id.clone(),
                    position.with_remaining(remaining, next_initial, next_maintenance)?,
                );
            }
            affected.push(position.position_id);
            remaining_to_close = remaining_to_close.checked_sub(close_units).ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity close remaining command quantity underflow",
                )
            })?;
        }
        if remaining_to_close != 0 {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity FIFO close did not consume the requested quantity",
            ));
        }
        let fee = command.fee();
        let cash_delta = realized.checked_sub(fee).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity close cashflow overflow",
            )
        })?;
        let intent_id = format!("commodity-intent-{}", &command_hash[..32]);
        let policy_hash = position_policy_hash(&affected, &self.positions)?;
        let intent = build_intent(
            intent_id,
            CommodityCashflowKindV1::Close,
            command.account_id(),
            command.contract(),
            command.side(),
            command.quantity(),
            command.exit_price(),
            command.game_day(),
            cash_delta,
            checked_neg(margin_release, "commodity close margin release")?,
            realized,
            fee,
            command.contract().margin_policy_id(),
            &policy_hash,
            affected.clone(),
            command_hash.clone(),
        )?;
        let receipt = CommodityCommandReceiptV1 {
            kind: CommodityCashflowKindV1::Close,
            account_id: command.account_id().to_owned(),
            client_request_id: command.client_request_id().to_owned(),
            request_key,
            command_hash,
            intent_id: intent.intent_id.clone(),
            intent: intent.clone(),
            affected_position_ids: affected.clone(),
        };
        candidate
            .intents
            .insert(intent.intent_id.clone(), intent.clone());
        candidate
            .receipts
            .insert(receipt.request_key.clone(), receipt);
        candidate.current_game_day = candidate.current_game_day.max(command.game_day());
        candidate.refresh_hash()?;
        *self = candidate;
        Ok(CommodityTradeOutcomeV1 {
            status: CommodityMutationStatusV1::Applied,
            intent,
            affected_position_ids: affected,
        })
    }

    /// 使用认证 mark 更新风险价和浮动盈亏，不产生现金变化。
    pub fn mark_to_market(
        &mut self,
        command: &CommodityMarkToMarketCommandV1,
    ) -> ProductResult<CommodityMarkOutcomeV1> {
        validate_mark_command(
            self.current_game_day,
            command.current_game_day(),
            command.current_tick(),
            command.mark(),
            false,
        )?;
        if !self
            .positions
            .values()
            .any(|position| position.contract == *command.mark().contract())
        {
            return Err(error(
                ProductErrorCode::UnknownComponent,
                "commodity mark contract has no open position",
            ));
        }
        if self.positions.values().any(|position| {
            position.contract == *command.mark().contract()
                && command.mark().game_day() < position.opened_game_day
        }) {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity mark predates a target position",
            ));
        }
        let key = command
            .mark()
            .contract()
            .contract_instrument_id()
            .to_owned();
        let mut same_evidence = false;
        if let Some(existing) = self.marks.get(&key) {
            if existing.contract != *command.mark().contract() {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "commodity contract instrument identity changed across marks",
                ));
            }
            if existing.evidence_hash == command.mark().evidence_hash() {
                same_evidence = true;
            } else if command.mark().game_day() < existing.game_day() {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity mark game day regressed",
                ));
            } else if command.mark().game_day() == existing.game_day() {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "commodity mark conflicts for the same game day",
                ));
            }
        }
        if !same_evidence
            && self.marks.len() >= MAX_COMMODITY_MARKS
            && !self.marks.contains_key(&key)
        {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity mark collection limit reached",
            ));
        }
        let mut candidate = self.clone();
        let mut marked = Vec::new();
        for (position_id, position) in &self.positions {
            if position.contract != *command.mark().contract() {
                continue;
            }
            if position
                .last_mark
                .as_ref()
                .is_some_and(|current| current.evidence_hash == command.mark().evidence_hash())
            {
                continue;
            }
            let gross = checked_quantity_product(
                position.quantity.units(),
                position.contract.multiplier_units().units(),
                "commodity mark gross quantity",
            )?;
            let unrealized =
                position
                    .side
                    .signed_pnl(position.entry_price, command.mark().price(), gross)?;
            let position_mark = CommodityPositionMarkV1 {
                mark_id: command.mark().mark_id().to_owned(),
                evidence_hash: command.mark().evidence_hash().to_owned(),
                game_day: command.mark().game_day(),
                price: command.mark().price(),
                unrealized_pnl: unrealized,
            };
            candidate
                .positions
                .insert(position_id.clone(), position.with_mark(&position_mark));
            marked.push(position_id.clone());
        }
        candidate.marks.insert(key, command.mark().clone());
        candidate.current_game_day = candidate.current_game_day.max(command.current_game_day());
        candidate.refresh_hash()?;
        *self = candidate;
        Ok(CommodityMarkOutcomeV1 {
            status: if marked.is_empty() && same_evidence {
                CommodityMutationStatusV1::Replayed
            } else {
                CommodityMutationStatusV1::Applied
            },
            marked_position_ids: marked,
            mark: command.mark().clone(),
        })
    }

    /// 到期时对账户剩余仓位执行一次现金结算，不自动选择下一合约。
    pub fn expire_to_cash(
        &mut self,
        command: &CommodityExpireToCashCommandV1,
    ) -> ProductResult<CommodityExpiryOutcomeV1> {
        let request_key = expiry_key(command.account_id(), command.contract());
        let command_hash = hash_expire_command(command)?;
        if let Some(existing) = self.expiries.get(&request_key) {
            if existing.command_hash != command_hash {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "commodity expiry command conflicts with settled state",
                ));
            }
            return Ok(CommodityExpiryOutcomeV1 {
                status: CommodityMutationStatusV1::Replayed,
                settlement: existing.clone(),
            });
        }
        if command.current_game_day() < self.current_game_day {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity expiry game day regressed",
            ));
        }
        if !command.contract().is_expired(command.current_game_day()) {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity contract has not reached expiry",
            ));
        }
        if command.final_mark().contract() != command.contract() {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "commodity final mark contract does not match expiry contract",
            ));
        }
        validate_mark_command(
            self.current_game_day,
            command.current_game_day(),
            command.current_tick(),
            command.final_mark(),
            true,
        )?;
        let mut candidate = self.clone();
        let mut intents = Vec::new();
        let mut long_units = 0_i64;
        let mut short_units = 0_i64;
        let mut total_cash = Money::zero();
        let mut total_margin = Money::zero();
        let mut total_realized = Money::zero();
        for side in [
            CommodityPositionSideV1::Long,
            CommodityPositionSideV1::Short,
        ] {
            let mut affected = Vec::new();
            let mut quantity_units = 0_i64;
            let mut realized = Money::zero();
            let mut margin = Money::zero();
            let mut positions = candidate
                .positions
                .values()
                .filter(|position| {
                    position.account_id == command.account_id()
                        && position.contract == *command.contract()
                        && position.side == side
                })
                .cloned()
                .collect::<Vec<_>>();
            positions.sort_by(|left, right| {
                left.open_sequence
                    .cmp(&right.open_sequence)
                    .then_with(|| left.position_id.cmp(&right.position_id))
            });
            for position in &positions {
                let gross = checked_quantity_product(
                    position.quantity.units(),
                    position.contract.multiplier_units().units(),
                    "commodity expiry gross quantity",
                )?;
                quantity_units = quantity_units
                    .checked_add(position.quantity.units())
                    .ok_or_else(|| {
                        error(
                            ProductErrorCode::InvalidQuantity,
                            "commodity expiry quantity overflow",
                        )
                    })?;
                realized = realized
                    .checked_add(position.side.signed_pnl(
                        position.entry_price,
                        command.final_mark().price(),
                        gross,
                    )?)
                    .map_err(|_| {
                        error(
                            ProductErrorCode::InvalidQuantity,
                            "commodity expiry realized PnL overflow",
                        )
                    })?;
                margin = margin.checked_add(position.initial_margin).map_err(|_| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "commodity expiry margin overflow",
                    )
                })?;
                affected.push(position.position_id.clone());
            }
            if positions.is_empty() {
                continue;
            }
            let quantity = quantity_from_units(quantity_units)?;
            if side == CommodityPositionSideV1::Long {
                long_units = quantity_units;
            } else {
                short_units = quantity_units;
            }
            let policy_hash = position_policy_hash(&affected, &candidate.positions)?;
            let intent_hash_input = format!("{}:{}", command_hash, side.persisted_name());
            let intent_id = format!(
                "commodity-intent-{}",
                &stable_hash(&intent_hash_input, INTENT_HASH_DOMAIN)?[..32]
            );
            let intent = build_intent(
                intent_id,
                CommodityCashflowKindV1::Expiry,
                command.account_id(),
                command.contract(),
                side,
                quantity,
                command.final_mark().price(),
                command.current_game_day(),
                realized,
                checked_neg(margin, "commodity expiry margin release")?,
                realized,
                Money::zero(),
                command.contract().margin_policy_id(),
                &policy_hash,
                affected.clone(),
                command_hash.clone(),
            )?;
            total_cash = total_cash.checked_add(realized).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity expiry cash overflow",
                )
            })?;
            total_margin = total_margin.checked_add(margin).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity expiry margin total overflow",
                )
            })?;
            total_realized = total_realized.checked_add(realized).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity expiry realized total overflow",
                )
            })?;
            for position in positions {
                candidate.positions.remove(&position.position_id);
            }
            candidate
                .intents
                .insert(intent.intent_id.clone(), intent.clone());
            intents.push(intent);
        }
        if intents.is_empty() {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity expiry has no remaining position",
            ));
        }
        if candidate.expiries.len() >= MAX_COMMODITY_EXPIRIES {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity expiry collection limit reached",
            ));
        }
        let settlement_id = format!("commodity-expiry-{}", &command_hash[..32]);
        let settlement = CommodityExpirySettlementV1 {
            settlement_id,
            command_hash,
            account_id: command.account_id().to_owned(),
            contract: command.contract().clone(),
            final_mark: command.final_mark().clone(),
            game_day: command.current_game_day(),
            intents,
            long_quantity: quantity_from_units(long_units)?,
            short_quantity: quantity_from_units(short_units)?,
            cash_delta: total_cash,
            margin_release: total_margin,
            realized_pnl: total_realized,
        };
        candidate.expiries.insert(request_key, settlement.clone());
        candidate.current_game_day = candidate.current_game_day.max(command.current_game_day());
        candidate.refresh_hash()?;
        *self = candidate;
        Ok(CommodityExpiryOutcomeV1 {
            status: CommodityMutationStatusV1::Applied,
            settlement,
        })
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        positions: BTreeMap<String, CommodityContractPositionV1>,
        intents: BTreeMap<String, CommodityCashflowIntentV1>,
        receipts: BTreeMap<String, CommodityCommandReceiptV1>,
        marks: BTreeMap<String, CommoditySettlementMarkV1>,
        expiries: BTreeMap<String, CommodityExpirySettlementV1>,
        next_open_sequence: u64,
        current_game_day: u64,
        expected_hash: String,
    ) -> ProductResult<Self> {
        let mut book = Self {
            positions,
            intents,
            receipts,
            marks,
            expiries,
            next_open_sequence,
            current_game_day,
            state_hash: String::new(),
        };
        book.validate()?;
        book.refresh_hash()?;
        if book.state_hash != expected_hash {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity contract book state hash mismatch",
            ));
        }
        Ok(book)
    }

    pub(crate) fn refresh_hash(&mut self) -> ProductResult<()> {
        self.state_hash = hash_book(self)?;
        Ok(())
    }

    fn validate(&self) -> ProductResult<()> {
        if self.positions.len() > MAX_COMMODITY_POSITIONS
            || self.intents.len() > MAX_COMMODITY_INTENTS
            || self.receipts.len() > MAX_COMMODITY_RECEIPTS
            || self.marks.len() > MAX_COMMODITY_MARKS
            || self.expiries.len() > MAX_COMMODITY_EXPIRIES
            || self.next_open_sequence == 0
        {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity contract book collection or sequence bounds are invalid",
            ));
        }
        let mut position_ids = BTreeSet::new();
        let mut open_sequences = BTreeSet::new();
        for (key, position) in &self.positions {
            if key != &position.position_id || !position_ids.insert(key.clone()) {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity contract book contains duplicate position identity",
                ));
            }
            if !self.intents.contains_key(&position.open_intent_id) {
                return Err(error(
                    ProductErrorCode::UnknownComponent,
                    "commodity position open intent is missing",
                ));
            }
            let open_intent = &self.intents[&position.open_intent_id];
            if open_intent.kind != CommodityCashflowKindV1::Open
                || open_intent.position_ids.len() != 1
                || open_intent.position_ids[0] != position.position_id
                || open_intent.account_id != position.account_id
                || open_intent.contract_instrument_id != position.contract.contract_instrument_id()
                || open_intent.contract_series_id != position.contract.series_id()
                || open_intent.commodity != *position.contract.commodity()
                || open_intent.side != position.side
                || open_intent.price != position.entry_price
                || open_intent.game_day != position.opened_game_day
                || open_intent.margin_policy_id != position.margin_policy_id
                || open_intent.margin_policy_hash != position.margin_policy_hash
                || position.quantity.units() > open_intent.quantity.units()
            {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "commodity position open intent identity mismatch",
                ));
            }
            if position.open_sequence >= self.next_open_sequence
                || !open_sequences.insert(position.open_sequence)
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity position sequence is duplicated or exceeds high-water mark",
                ));
            }
            if position.quantity.units() <= 0
                || position.initial_margin.is_negative()
                || position.maintenance_margin.is_negative()
                || position.maintenance_margin > position.initial_margin
                || position.margin_policy_id != position.contract.margin_policy_id()
                || position.initial_margin_ppm.ppm() < 500_000
                || position.maintenance_margin_ppm.ppm() <= 0
                || position.maintenance_margin_ppm > position.initial_margin_ppm
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity position margin or contract fields are invalid",
                ));
            }
            let current_notional = commodity_notional(
                position.entry_price,
                position.quantity,
                position.contract.multiplier_units(),
            )?;
            let expected_initial =
                margin_amount(current_notional, position.initial_margin_ppm, true)?;
            let expected_maintenance =
                margin_amount(current_notional, position.maintenance_margin_ppm, false)?;
            let original_notional = commodity_notional(
                open_intent.price,
                open_intent.quantity,
                position.contract.multiplier_units(),
            )?;
            let expected_open_margin =
                margin_amount(original_notional, position.initial_margin_ppm, true)?;
            if position.initial_margin != expected_initial
                || position.maintenance_margin != expected_maintenance
                || open_intent.margin_delta != expected_open_margin
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity position margin does not reconcile with its open intent",
                ));
            }
            if let Some(mark) = position.last_mark.as_ref() {
                let stored = self
                    .marks
                    .get(position.contract.contract_instrument_id())
                    .ok_or_else(|| {
                        error(
                            ProductErrorCode::UnknownComponent,
                            "commodity position mark evidence is missing",
                        )
                    })?;
                let gross = checked_quantity_product(
                    position.quantity.units(),
                    position.contract.multiplier_units().units(),
                    "commodity stored mark gross quantity",
                )?;
                let expected_unrealized =
                    position
                        .side
                        .signed_pnl(position.entry_price, mark.price, gross)?;
                if stored.evidence_hash != mark.evidence_hash
                    || stored.mark_id != mark.mark_id
                    || stored.game_day != mark.game_day
                    || stored.price != mark.price
                    || expected_unrealized != mark.unrealized_pnl
                {
                    return Err(error(
                        ProductErrorCode::InvalidState,
                        "commodity position mark state mismatch",
                    ));
                }
            }
        }
        let mut intent_business_keys = BTreeSet::new();
        let mut historical_position_ids = BTreeSet::new();
        for (key, intent) in &self.intents {
            if key != &intent.intent_id
                || !intent_business_keys.insert(intent.ledger_business_key.clone())
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity contract book contains duplicate intent identity",
                ));
            }
            if intent.intent_hash != hash_intent(intent)? {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity intent hash mismatch",
                ));
            }
            validate_intent_semantics(intent)?;
            if intent.kind == CommodityCashflowKindV1::Open
                && (intent.position_ids.len() != 1
                    || !historical_position_ids.insert(intent.position_ids[0].clone()))
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity open intent position identity is duplicated",
                ));
            }
        }
        for (key, receipt) in &self.receipts {
            let mut affected = BTreeSet::new();
            if key != &receipt.request_key
                || receipt.request_key
                    != request_key(
                        match receipt.kind {
                            CommodityCashflowKindV1::Open => "open",
                            CommodityCashflowKindV1::Close => "close",
                            CommodityCashflowKindV1::Expiry => {
                                return Err(error(
                                    ProductErrorCode::InvalidState,
                                    "commodity receipt cannot use expiry kind",
                                ));
                            }
                        },
                        &receipt.account_id,
                        &receipt.client_request_id,
                    )
                || receipt.kind != receipt.intent.kind
                || receipt.account_id != receipt.intent.account_id
                || receipt.intent_id != receipt.intent.intent_id
                || receipt.intent_id != format!("commodity-intent-{}", &receipt.command_hash[..32])
                || !self.intents.contains_key(&receipt.intent_id)
                || receipt.affected_position_ids != receipt.intent.position_ids
                || receipt.affected_position_ids.iter().any(|position_id| {
                    !affected.insert(position_id.clone())
                        || !historical_position_ids.contains(position_id)
                })
            {
                return Err(error(
                    ProductErrorCode::ComponentMismatch,
                    "commodity command receipt reference mismatch",
                ));
            }
        }
        for (key, mark) in &self.marks {
            if key != mark.contract.contract_instrument_id()
                || mark.evidence_hash != hash_mark(mark)?
                || mark.game_day > self.current_game_day
                || mark.game_day > mark.contract.expiry_game_day()
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity mark reference or time mismatch",
                ));
            }
        }
        for (key, expiry) in &self.expiries {
            if key != &expiry_key(&expiry.account_id, &expiry.contract)
                || expiry.final_mark.contract != expiry.contract
                || expiry.game_day > self.current_game_day
                || expiry.game_day < expiry.contract.expiry_game_day()
                || expiry.final_mark.game_day > expiry.contract.expiry_game_day()
                || expiry.settlement_id
                    != format!("commodity-expiry-{}", &expiry.command_hash[..32])
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity expiry reference or time mismatch",
                ));
            }
            for intent in &expiry.intents {
                if self.intents.get(intent.intent_id()) != Some(intent) {
                    return Err(error(
                        ProductErrorCode::UnknownComponent,
                        "commodity expiry intent is missing from book intents",
                    ));
                }
            }
            validate_expiry_totals(expiry)?;
        }
        Ok(())
    }
}

fn validate_intent_semantics(intent: &CommodityCashflowIntentV1) -> ProductResult<()> {
    let mut position_ids = BTreeSet::new();
    if intent.quantity.units() <= 0
        || intent.position_ids.is_empty()
        || intent
            .position_ids
            .iter()
            .any(|position_id| !position_ids.insert(position_id))
        || intent.ledger_business_key
            != format!("sector_bourse.commodity-contract/{}", intent.intent_id)
        || intent.fee.is_negative()
        || intent.cash_delta
            != intent.realized_pnl.checked_sub(intent.fee).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity intent cashflow reconciliation overflow",
                )
            })?
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity intent economics or identity are inconsistent",
        ));
    }
    match intent.kind {
        CommodityCashflowKindV1::Open => {
            if intent.realized_pnl != Money::zero()
                || intent.margin_delta != intent.margin_delta.max(Money::zero())
            {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity open intent margin or PnL is invalid",
                ));
            }
        }
        CommodityCashflowKindV1::Close | CommodityCashflowKindV1::Expiry => {
            if !intent.margin_delta.is_negative() && intent.margin_delta != Money::zero() {
                return Err(error(
                    ProductErrorCode::InvalidState,
                    "commodity close or expiry margin delta must be non-positive",
                ));
            }
        }
    }
    Ok(())
}

/// 带 schema 版本的商品合约持仓 book snapshot。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityContractBookSnapshotV1 {
    book: CommodityContractBookV1,
}

impl CommodityContractBookSnapshotV1 {
    /// 创建 snapshot。
    #[must_use]
    pub const fn new(book: CommodityContractBookV1) -> Self {
        Self { book }
    }

    /// 返回 book。
    #[must_use]
    pub const fn book(&self) -> &CommodityContractBookV1 {
        &self.book
    }

    /// 消费 snapshot 并返回 book。
    #[must_use]
    pub fn into_book(self) -> CommodityContractBookV1 {
        self.book
    }
}

/// 编码商品合约持仓 book 为严格规范 JSON。
pub fn encode_commodity_contract_book(
    snapshot: &CommodityContractBookSnapshotV1,
) -> ProductResult<String> {
    let document = BookSnapshotJson::from_domain(snapshot.book())?;
    let encoded = serde_json::to_string(&document).map_err(|failure| {
        error(
            ProductErrorCode::InvalidState,
            format!("commodity contract book JSON encode failed: {failure}"),
        )
    })?;
    if encoded.len() > MAX_COMMODITY_CONTRACT_BOOK_BYTES {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "commodity contract book exceeds the canonical size limit",
        ));
    }
    Ok(encoded)
}

/// 解码并验证商品合约持仓 book。未知字段、重复身份和非规范 JSON 均失败关闭。
pub fn decode_commodity_contract_book(
    source: &str,
) -> ProductResult<CommodityContractBookSnapshotV1> {
    if source.is_empty() || source.len() > MAX_COMMODITY_CONTRACT_BOOK_BYTES {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "commodity contract book JSON is empty or exceeds the size limit",
        ));
    }
    let document: BookSnapshotJson = serde_json::from_str(source).map_err(|failure| {
        error(
            ProductErrorCode::InvalidState,
            format!("invalid commodity contract book JSON: {failure}"),
        )
    })?;
    if document.schema_version != COMMODITY_CONTRACT_BOOK_SCHEMA_VERSION
        || document.canonical_encoding_version != COMMODITY_CONTRACT_BOOK_CANONICAL_VERSION
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity contract book schema or canonical version mismatch",
        ));
    }
    let book = document.into_domain()?;
    let snapshot = CommodityContractBookSnapshotV1::new(book);
    if encode_commodity_contract_book(&snapshot)? != source {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity contract book JSON is not canonical",
        ));
    }
    Ok(snapshot)
}

fn validate_mark_command(
    book_game_day: u64,
    current_game_day: u64,
    current_tick: u64,
    mark: &CommoditySettlementMarkV1,
    allow_expiry_day: bool,
) -> ProductResult<()> {
    if current_game_day < book_game_day {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity mark current game day regressed",
        ));
    }
    if mark.game_day() > current_game_day {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity mark is from the future",
        ));
    }
    if mark.game_day() > mark.contract().expiry_game_day()
        || (!allow_expiry_day && mark.game_day() == mark.contract().expiry_game_day())
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity mark is after the contract trading boundary",
        ));
    }
    if allow_expiry_day && mark.game_day() < mark.contract().last_trade_game_day() {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity final mark predates the last trading day",
        ));
    }
    if current_tick < mark.certified_at_tick() || current_tick > mark.valid_until_tick() {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity mark is not valid at the current tick",
        ));
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn build_intent(
    intent_id: String,
    kind: CommodityCashflowKindV1,
    account_id: &str,
    contract: &CommodityContractV1,
    side: CommodityPositionSideV1,
    quantity: Quantity,
    price: Price,
    game_day: u64,
    cash_delta: Money,
    margin_delta: Money,
    realized_pnl: Money,
    fee: Money,
    margin_policy_id: &str,
    margin_policy_hash: &str,
    position_ids: Vec<String>,
    command_hash: String,
) -> ProductResult<CommodityCashflowIntentV1> {
    if quantity.units() <= 0 || position_ids.is_empty() {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "commodity intent quantity and position references must be non-empty",
        ));
    }
    let mut unique_positions = BTreeSet::new();
    if position_ids
        .iter()
        .any(|position_id| !unique_positions.insert(position_id.clone()))
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity intent contains duplicate position references",
        ));
    }
    let mut intent = CommodityCashflowIntentV1 {
        intent_id,
        ledger_business_key: String::new(),
        kind,
        account_id: account_id.to_owned(),
        contract_instrument_id: contract.contract_instrument_id().to_owned(),
        contract_series_id: contract.series_id().to_owned(),
        commodity: contract.commodity().clone(),
        side,
        quantity,
        price,
        game_day,
        cash_delta,
        margin_delta,
        realized_pnl,
        fee,
        margin_policy_id: margin_policy_id.to_owned(),
        margin_policy_hash: margin_policy_hash.to_owned(),
        position_ids,
        command_hash,
        intent_hash: String::new(),
    };
    intent.ledger_business_key = format!("sector_bourse.commodity-contract/{}", intent.intent_id);
    intent.intent_hash = hash_intent(&intent)?;
    Ok(intent)
}

fn margin_amount(notional: Money, rate: RatePpm, round_up: bool) -> ProductResult<Money> {
    let product = i128::from(notional.minor_units())
        .checked_mul(i128::from(rate.ppm()))
        .ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity margin multiplication overflow",
            )
        })?;
    let divisor = i128::from(RATE_PPM_UNIT_DENOMINATOR);
    let mut result = product.checked_div(divisor).ok_or_else(|| {
        error(
            ProductErrorCode::InvalidQuantity,
            "commodity margin division failed",
        )
    })?;
    let remainder = product.checked_rem(divisor).ok_or_else(|| {
        error(
            ProductErrorCode::InvalidQuantity,
            "commodity margin remainder failed",
        )
    })?;
    if round_up && remainder != 0 {
        result = result.checked_add(1).ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity margin rounding overflow",
            )
        })?;
    }
    Ok(Money::from_minor_units(i64::try_from(result).map_err(
        |_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity margin exceeds Java long",
            )
        },
    )?))
}

fn position_policy_hash(
    position_ids: &[String],
    positions: &BTreeMap<String, CommodityContractPositionV1>,
) -> ProductResult<String> {
    let mut expected = None;
    for position_id in position_ids {
        if let Some(position) = positions.get(position_id) {
            if let Some(existing) = expected.as_ref() {
                if existing != &position.margin_policy_hash {
                    return Err(error(
                        ProductErrorCode::ComponentMismatch,
                        "commodity positions use different margin policy hashes",
                    ));
                }
            } else {
                expected = Some(position.margin_policy_hash.clone());
            }
        }
    }
    expected.ok_or_else(|| {
        error(
            ProductErrorCode::UnknownComponent,
            "commodity intent has no matching position policy",
        )
    })
}

fn checked_raw_product(left: i64, right: i64, label: &'static str) -> ProductResult<Money> {
    let product = i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, label))?;
    Ok(Money::from_minor_units(i64::try_from(product).map_err(
        |_| error(ProductErrorCode::InvalidQuantity, label),
    )?))
}

fn checked_quantity_product(left: i64, right: i64, label: &'static str) -> ProductResult<i64> {
    i128::from(left)
        .checked_mul(i128::from(right))
        .and_then(|value| i64::try_from(value).ok())
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, label))
}

fn checked_neg(value: Money, label: &'static str) -> ProductResult<Money> {
    value
        .minor_units()
        .checked_neg()
        .map(Money::from_minor_units)
        .ok_or_else(|| error(ProductErrorCode::InvalidQuantity, label))
}

fn quantity_from_units(value: i64) -> ProductResult<Quantity> {
    Quantity::from_units(value).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            "commodity quantity is outside its valid range",
        )
    })
}

fn request_key(kind: &str, account_id: &str, request_id: &str) -> String {
    format!(
        "{kind}:{}:{account_id}:{}:{request_id}",
        account_id.len(),
        request_id.len()
    )
}

fn expiry_key(account_id: &str, contract: &CommodityContractV1) -> String {
    format!(
        "{}:{}:{}:{}",
        account_id.len(),
        account_id,
        contract.contract_instrument_id().len(),
        contract.contract_instrument_id()
    )
}

fn require_sha256(value: String, field: &'static str) -> ProductResult<String> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(error(
            ProductErrorCode::InvalidIdentifier,
            format!("{field} must be lower-case SHA-256"),
        ));
    }
    Ok(value)
}

fn require_internal_key(
    value: String,
    field: &'static str,
    maximum: usize,
) -> ProductResult<String> {
    if value.is_empty() || value.len() > maximum || !value.is_ascii() {
        return Err(error(
            ProductErrorCode::InvalidIdentifier,
            format!("{field} must be bounded ASCII"),
        ));
    }
    Ok(value)
}

fn hash_open_command(command: &CommodityOpenCommandV1) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(COMMAND_HASH_DOMAIN).map_err(map_canonical)?;
    writer.text("kind").map_err(map_canonical)?;
    writer.text("OPEN").map_err(map_canonical)?;
    write_contract(&mut writer, &command.contract)?;
    writer.text("accountId").map_err(map_canonical)?;
    writer.text(&command.account_id).map_err(map_canonical)?;
    writer.text("clientRequestId").map_err(map_canonical)?;
    writer
        .text(&command.client_request_id)
        .map_err(map_canonical)?;
    writer.text("side").map_err(map_canonical)?;
    writer
        .text(command.side.persisted_name())
        .map_err(map_canonical)?;
    writer
        .signed_long("quantity", command.quantity.units())
        .map_err(map_canonical)?;
    writer
        .signed_long("entryPriceRaw", command.entry_price.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long("gameDay", java_long(command.game_day, "gameDay")?)
        .map_err(map_canonical)?;
    writer
        .signed_long("feeMinorUnits", command.fee.minor_units())
        .map_err(map_canonical)?;
    writer.text("marginReservationId").map_err(map_canonical)?;
    writer
        .text(&command.margin_reservation_id)
        .map_err(map_canonical)?;
    Ok(writer.finish_hex())
}

fn hash_close_command(command: &CommodityCloseCommandV1) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(COMMAND_HASH_DOMAIN).map_err(map_canonical)?;
    writer.text("kind").map_err(map_canonical)?;
    writer.text("CLOSE").map_err(map_canonical)?;
    write_contract(&mut writer, &command.contract)?;
    writer.text("accountId").map_err(map_canonical)?;
    writer.text(&command.account_id).map_err(map_canonical)?;
    writer.text("clientRequestId").map_err(map_canonical)?;
    writer
        .text(&command.client_request_id)
        .map_err(map_canonical)?;
    writer.text("side").map_err(map_canonical)?;
    writer
        .text(command.side.persisted_name())
        .map_err(map_canonical)?;
    writer
        .signed_long("quantity", command.quantity.units())
        .map_err(map_canonical)?;
    writer
        .signed_long("exitPriceRaw", command.exit_price.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long("gameDay", java_long(command.game_day, "gameDay")?)
        .map_err(map_canonical)?;
    writer
        .signed_long("feeMinorUnits", command.fee.minor_units())
        .map_err(map_canonical)?;
    Ok(writer.finish_hex())
}

fn hash_expire_command(command: &CommodityExpireToCashCommandV1) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(COMMAND_HASH_DOMAIN).map_err(map_canonical)?;
    writer.text("kind").map_err(map_canonical)?;
    writer.text("EXPIRY").map_err(map_canonical)?;
    write_contract(&mut writer, &command.contract)?;
    writer.text("accountId").map_err(map_canonical)?;
    writer.text(&command.account_id).map_err(map_canonical)?;
    writer.text("clientRequestId").map_err(map_canonical)?;
    writer
        .text(&command.client_request_id)
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "currentGameDay",
            java_long(command.current_game_day, "currentGameDay")?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "currentTick",
            java_long(command.current_tick, "currentTick")?,
        )
        .map_err(map_canonical)?;
    writer
        .text("finalMarkEvidenceHash")
        .map_err(map_canonical)?;
    writer
        .text(&command.final_mark.evidence_hash)
        .map_err(map_canonical)?;
    Ok(writer.finish_hex())
}

fn write_contract(
    writer: &mut CanonicalWriter,
    contract: &CommodityContractV1,
) -> ProductResult<()> {
    writer.text("seriesId").map_err(map_canonical)?;
    writer.text(contract.series_id()).map_err(map_canonical)?;
    writer.text("sourceModId").map_err(map_canonical)?;
    writer
        .text(contract.commodity().source_mod_id())
        .map_err(map_canonical)?;
    writer.text("commodityId").map_err(map_canonical)?;
    writer
        .text(contract.commodity().commodity_id())
        .map_err(map_canonical)?;
    writer.text("contractInstrumentId").map_err(map_canonical)?;
    writer
        .text(contract.contract_instrument_id())
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "lastTradeGameDay",
            java_long(contract.last_trade_game_day(), "lastTradeGameDay")?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "expiryGameDay",
            java_long(contract.expiry_game_day(), "expiryGameDay")?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long("multiplierUnits", contract.multiplier_units().units())
        .map_err(map_canonical)?;
    writer.text("marginPolicyId").map_err(map_canonical)?;
    writer
        .text(contract.margin_policy_id())
        .map_err(map_canonical)
}

#[allow(clippy::too_many_arguments)]
fn compute_mark_hash(
    mark_id: &str,
    contract: &CommodityContractV1,
    game_day: u64,
    price: Price,
    certified_at_tick: u64,
    valid_until_tick: u64,
    source_id: &str,
    source_hash: &str,
) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(MARK_HASH_DOMAIN).map_err(map_canonical)?;
    writer.text("markId").map_err(map_canonical)?;
    writer.text(mark_id).map_err(map_canonical)?;
    write_contract(&mut writer, contract)?;
    writer
        .signed_long("gameDay", java_long(game_day, "gameDay")?)
        .map_err(map_canonical)?;
    writer
        .signed_long("priceRaw", price.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "certifiedAtTick",
            java_long(certified_at_tick, "certifiedAtTick")?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "validUntilTick",
            java_long(valid_until_tick, "validUntilTick")?,
        )
        .map_err(map_canonical)?;
    writer.text("sourceId").map_err(map_canonical)?;
    writer.text(source_id).map_err(map_canonical)?;
    writer.text("sourceHash").map_err(map_canonical)?;
    writer.text(source_hash).map_err(map_canonical)?;
    Ok(writer.finish_hex())
}

fn hash_mark(mark: &CommoditySettlementMarkV1) -> ProductResult<String> {
    compute_mark_hash(
        &mark.mark_id,
        &mark.contract,
        mark.game_day,
        mark.price,
        mark.certified_at_tick,
        mark.valid_until_tick,
        &mark.source_id,
        &mark.source_hash,
    )
}

fn hash_intent(intent: &CommodityCashflowIntentV1) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(INTENT_HASH_DOMAIN).map_err(map_canonical)?;
    writer.text("intentId").map_err(map_canonical)?;
    writer.text(&intent.intent_id).map_err(map_canonical)?;
    writer.text("ledgerBusinessKey").map_err(map_canonical)?;
    writer
        .text(&intent.ledger_business_key)
        .map_err(map_canonical)?;
    writer.text("kind").map_err(map_canonical)?;
    writer
        .text(intent.kind.persisted_name())
        .map_err(map_canonical)?;
    writer.text("accountId").map_err(map_canonical)?;
    writer.text(&intent.account_id).map_err(map_canonical)?;
    writer.text("contractInstrumentId").map_err(map_canonical)?;
    writer
        .text(&intent.contract_instrument_id)
        .map_err(map_canonical)?;
    writer.text("contractSeriesId").map_err(map_canonical)?;
    writer
        .text(&intent.contract_series_id)
        .map_err(map_canonical)?;
    writer.text("sourceModId").map_err(map_canonical)?;
    writer
        .text(intent.commodity.source_mod_id())
        .map_err(map_canonical)?;
    writer.text("commodityId").map_err(map_canonical)?;
    writer
        .text(intent.commodity.commodity_id())
        .map_err(map_canonical)?;
    writer.text("side").map_err(map_canonical)?;
    writer
        .text(intent.side.persisted_name())
        .map_err(map_canonical)?;
    writer
        .signed_long("quantity", intent.quantity.units())
        .map_err(map_canonical)?;
    writer
        .signed_long("priceRaw", intent.price.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long("gameDay", java_long(intent.game_day, "gameDay")?)
        .map_err(map_canonical)?;
    writer
        .signed_long("cashDelta", intent.cash_delta.minor_units())
        .map_err(map_canonical)?;
    writer
        .signed_long("marginDelta", intent.margin_delta.minor_units())
        .map_err(map_canonical)?;
    writer
        .signed_long("realizedPnl", intent.realized_pnl.minor_units())
        .map_err(map_canonical)?;
    writer
        .signed_long("fee", intent.fee.minor_units())
        .map_err(map_canonical)?;
    writer.text("marginPolicyId").map_err(map_canonical)?;
    writer
        .text(&intent.margin_policy_id)
        .map_err(map_canonical)?;
    writer.text("marginPolicyHash").map_err(map_canonical)?;
    writer
        .text(&intent.margin_policy_hash)
        .map_err(map_canonical)?;
    writer.text("positionCount").map_err(map_canonical)?;
    writer
        .unsigned_int(
            "positionCount",
            u32::try_from(intent.position_ids.len()).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity intent position count exceeds u32",
                )
            })?,
        )
        .map_err(map_canonical)?;
    for position_id in &intent.position_ids {
        writer.text("positionId").map_err(map_canonical)?;
        writer.text(position_id).map_err(map_canonical)?;
    }
    writer.text("commandHash").map_err(map_canonical)?;
    writer.text(&intent.command_hash).map_err(map_canonical)?;
    Ok(writer.finish_hex())
}

fn hash_book(book: &CommodityContractBookV1) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(BOOK_HASH_DOMAIN).map_err(map_canonical)?;
    writer
        .signed_long(
            "currentGameDay",
            java_long(book.current_game_day, "currentGameDay")?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "nextOpenSequence",
            java_long(book.next_open_sequence, "nextOpenSequence")?,
        )
        .map_err(map_canonical)?;
    write_len(&mut writer, "positionCount", book.positions.len())?;
    for position in book.positions.values() {
        write_position(&mut writer, position)?;
    }
    write_len(&mut writer, "intentCount", book.intents.len())?;
    for intent in book.intents.values() {
        writer.text("intentHash").map_err(map_canonical)?;
        writer.text(&intent.intent_hash).map_err(map_canonical)?;
    }
    write_len(&mut writer, "receiptCount", book.receipts.len())?;
    for receipt in book.receipts.values() {
        writer.text("kind").map_err(map_canonical)?;
        writer
            .text(receipt.kind.persisted_name())
            .map_err(map_canonical)?;
        writer.text("accountId").map_err(map_canonical)?;
        writer.text(&receipt.account_id).map_err(map_canonical)?;
        writer.text("clientRequestId").map_err(map_canonical)?;
        writer
            .text(&receipt.client_request_id)
            .map_err(map_canonical)?;
        writer.text("requestKey").map_err(map_canonical)?;
        writer.text(&receipt.request_key).map_err(map_canonical)?;
        writer.text("commandHash").map_err(map_canonical)?;
        writer.text(&receipt.command_hash).map_err(map_canonical)?;
        writer.text("intentId").map_err(map_canonical)?;
        writer.text(&receipt.intent_id).map_err(map_canonical)?;
        write_len(
            &mut writer,
            "affectedPositionCount",
            receipt.affected_position_ids.len(),
        )?;
        for position_id in &receipt.affected_position_ids {
            writer.text("affectedPositionId").map_err(map_canonical)?;
            writer.text(position_id).map_err(map_canonical)?;
        }
    }
    write_len(&mut writer, "markCount", book.marks.len())?;
    for mark in book.marks.values() {
        writer.text("markHash").map_err(map_canonical)?;
        writer.text(&mark.evidence_hash).map_err(map_canonical)?;
    }
    write_len(&mut writer, "expiryCount", book.expiries.len())?;
    for expiry in book.expiries.values() {
        writer.text("settlementId").map_err(map_canonical)?;
        writer.text(&expiry.settlement_id).map_err(map_canonical)?;
        writer.text("commandHash").map_err(map_canonical)?;
        writer.text(&expiry.command_hash).map_err(map_canonical)?;
        writer.text("finalMarkHash").map_err(map_canonical)?;
        writer
            .text(&expiry.final_mark.evidence_hash)
            .map_err(map_canonical)?;
        for intent in &expiry.intents {
            writer.text("intentId").map_err(map_canonical)?;
            writer.text(&intent.intent_id).map_err(map_canonical)?;
        }
    }
    Ok(writer.finish_hex())
}

fn write_position(
    writer: &mut CanonicalWriter,
    position: &CommodityContractPositionV1,
) -> ProductResult<()> {
    writer.text("positionId").map_err(map_canonical)?;
    writer.text(&position.position_id).map_err(map_canonical)?;
    writer.text("accountId").map_err(map_canonical)?;
    writer.text(&position.account_id).map_err(map_canonical)?;
    write_contract(writer, &position.contract)?;
    writer.text("side").map_err(map_canonical)?;
    writer
        .text(position.side.persisted_name())
        .map_err(map_canonical)?;
    writer
        .signed_long("quantity", position.quantity.units())
        .map_err(map_canonical)?;
    writer
        .signed_long("entryPriceRaw", position.entry_price.raw())
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "openedGameDay",
            java_long(position.opened_game_day, "openedGameDay")?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "openSequence",
            java_long(position.open_sequence, "openSequence")?,
        )
        .map_err(map_canonical)?;
    writer
        .signed_long("initialMargin", position.initial_margin.minor_units())
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "maintenanceMargin",
            position.maintenance_margin.minor_units(),
        )
        .map_err(map_canonical)?;
    writer.text("marginPolicyId").map_err(map_canonical)?;
    writer
        .text(&position.margin_policy_id)
        .map_err(map_canonical)?;
    writer.text("marginPolicyHash").map_err(map_canonical)?;
    writer
        .text(&position.margin_policy_hash)
        .map_err(map_canonical)?;
    writer
        .signed_long("initialMarginPpm", position.initial_margin_ppm.ppm())
        .map_err(map_canonical)?;
    writer
        .signed_long(
            "maintenanceMarginPpm",
            position.maintenance_margin_ppm.ppm(),
        )
        .map_err(map_canonical)?;
    writer.text("marginReservationId").map_err(map_canonical)?;
    writer
        .text(&position.margin_reservation_id)
        .map_err(map_canonical)?;
    writer.text("openIntentId").map_err(map_canonical)?;
    writer
        .text(&position.open_intent_id)
        .map_err(map_canonical)?;
    match &position.last_mark {
        Some(mark) => {
            writer.text("lastMark").map_err(map_canonical)?;
            writer.text("markId").map_err(map_canonical)?;
            writer.text(&mark.mark_id).map_err(map_canonical)?;
            writer.text("evidenceHash").map_err(map_canonical)?;
            writer.text(&mark.evidence_hash).map_err(map_canonical)?;
            writer
                .signed_long("gameDay", java_long(mark.game_day, "markGameDay")?)
                .map_err(map_canonical)?;
            writer
                .signed_long("priceRaw", mark.price.raw())
                .map_err(map_canonical)?;
            writer
                .signed_long("unrealizedPnl", mark.unrealized_pnl.minor_units())
                .map_err(map_canonical)?;
        }
        None => {
            writer.text("lastMark").map_err(map_canonical)?;
            writer.text("NONE").map_err(map_canonical)?;
        }
    }
    Ok(())
}

fn write_len(writer: &mut CanonicalWriter, tag: &str, value: usize) -> ProductResult<()> {
    writer.text(tag).map_err(map_canonical)?;
    writer
        .unsigned_int(
            tag,
            u32::try_from(value).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    format!("{tag} exceeds u32"),
                )
            })?,
        )
        .map_err(map_canonical)
}

fn stable_hash(value: &str, domain: &str) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(domain).map_err(map_canonical)?;
    writer.text("value").map_err(map_canonical)?;
    writer.text(value).map_err(map_canonical)?;
    Ok(writer.finish_hex())
}

fn java_long(value: u64, field: &'static str) -> ProductResult<i64> {
    i64::try_from(value).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            format!("{field} exceeds Java long"),
        )
    })
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BookSnapshotJson {
    schema_version: u32,
    canonical_encoding_version: u32,
    positions: Vec<PositionJson>,
    intents: Vec<IntentJson>,
    receipts: Vec<ReceiptJson>,
    marks: Vec<MarkJson>,
    expiries: Vec<ExpiryJson>,
    next_open_sequence: i64,
    current_game_day: i64,
    state_hash: String,
}

impl BookSnapshotJson {
    fn from_domain(book: &CommodityContractBookV1) -> ProductResult<Self> {
        Ok(Self {
            schema_version: COMMODITY_CONTRACT_BOOK_SCHEMA_VERSION,
            canonical_encoding_version: COMMODITY_CONTRACT_BOOK_CANONICAL_VERSION,
            positions: book
                .positions
                .values()
                .map(PositionJson::from_domain)
                .collect::<ProductResult<Vec<_>>>()?,
            intents: book
                .intents
                .values()
                .map(IntentJson::from_domain)
                .collect::<ProductResult<Vec<_>>>()?,
            receipts: book
                .receipts
                .values()
                .map(ReceiptJson::from_domain)
                .collect(),
            marks: book
                .marks
                .values()
                .map(MarkJson::from_domain)
                .collect::<ProductResult<Vec<_>>>()?,
            expiries: book
                .expiries
                .values()
                .map(ExpiryJson::from_domain)
                .collect::<ProductResult<Vec<_>>>()?,
            next_open_sequence: java_long(book.next_open_sequence, "nextOpenSequence")?,
            current_game_day: java_long(book.current_game_day, "currentGameDay")?,
            state_hash: book.state_hash.clone(),
        })
    }

    fn into_domain(self) -> ProductResult<CommodityContractBookV1> {
        let mut positions = BTreeMap::new();
        for value in self.positions {
            let position = value.into_domain()?;
            put_unique(
                &mut positions,
                position.position_id.clone(),
                position,
                "duplicate commodity position identity",
            )?;
        }
        let mut intents = BTreeMap::new();
        for value in self.intents {
            let intent = value.into_domain()?;
            put_unique(
                &mut intents,
                intent.intent_id.clone(),
                intent,
                "duplicate commodity intent identity",
            )?;
        }
        let mut receipts = BTreeMap::new();
        for value in self.receipts {
            let receipt = value.into_domain(&intents)?;
            put_unique(
                &mut receipts,
                receipt.request_key.clone(),
                receipt,
                "duplicate commodity receipt identity",
            )?;
        }
        let mut marks = BTreeMap::new();
        for value in self.marks {
            let mark = value.into_domain()?;
            put_unique(
                &mut marks,
                mark.contract.contract_instrument_id().to_owned(),
                mark,
                "duplicate commodity mark identity",
            )?;
        }
        let mut expiries = BTreeMap::new();
        for value in self.expiries {
            let expiry = value.into_domain(&intents)?;
            put_unique(
                &mut expiries,
                expiry_key(&expiry.account_id, &expiry.contract),
                expiry,
                "duplicate commodity expiry identity",
            )?;
        }
        CommodityContractBookV1::from_parts(
            positions,
            intents,
            receipts,
            marks,
            expiries,
            non_negative_u64(self.next_open_sequence, "nextOpenSequence")?,
            non_negative_u64(self.current_game_day, "currentGameDay")?,
            self.state_hash,
        )
        .map_err(|failure| error(ProductErrorCode::InvalidState, failure.diagnostic()))
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CommodityKeyJson {
    source_mod_id: String,
    commodity_id: String,
}

impl CommodityKeyJson {
    fn from_domain(value: &CommodityKeyV1) -> Self {
        Self {
            source_mod_id: value.source_mod_id().to_owned(),
            commodity_id: value.commodity_id().to_owned(),
        }
    }

    fn into_domain(self) -> ProductResult<CommodityKeyV1> {
        CommodityKeyV1::new(self.source_mod_id, self.commodity_id)
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ContractJson {
    series_id: String,
    commodity: CommodityKeyJson,
    contract_instrument_id: String,
    last_trade_game_day: i64,
    expiry_game_day: i64,
    multiplier_units: i64,
    margin_policy_id: String,
}

impl ContractJson {
    fn from_domain(value: &CommodityContractV1) -> ProductResult<Self> {
        Ok(Self {
            series_id: value.series_id().to_owned(),
            commodity: CommodityKeyJson::from_domain(value.commodity()),
            contract_instrument_id: value.contract_instrument_id().to_owned(),
            last_trade_game_day: java_long(value.last_trade_game_day(), "lastTradeGameDay")?,
            expiry_game_day: java_long(value.expiry_game_day(), "expiryGameDay")?,
            multiplier_units: value.multiplier_units().units(),
            margin_policy_id: value.margin_policy_id().to_owned(),
        })
    }

    fn into_domain(self) -> ProductResult<CommodityContractV1> {
        CommodityContractV1::new(
            self.series_id,
            self.commodity.into_domain()?,
            self.contract_instrument_id,
            non_negative_u64(self.last_trade_game_day, "lastTradeGameDay")?,
            non_negative_u64(self.expiry_game_day, "expiryGameDay")?,
            quantity_from_units(self.multiplier_units)?,
            self.margin_policy_id,
        )
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct PositionMarkJson {
    mark_id: String,
    evidence_hash: String,
    game_day: i64,
    price_raw: i64,
    unrealized_pnl_minor_units: i64,
}

impl PositionMarkJson {
    fn from_domain(value: &CommodityPositionMarkV1) -> ProductResult<Self> {
        Ok(Self {
            mark_id: value.mark_id.clone(),
            evidence_hash: value.evidence_hash.clone(),
            game_day: java_long(value.game_day, "markGameDay")?,
            price_raw: value.price.raw(),
            unrealized_pnl_minor_units: value.unrealized_pnl.minor_units(),
        })
    }

    fn into_domain(self) -> ProductResult<CommodityPositionMarkV1> {
        Ok(CommodityPositionMarkV1 {
            mark_id: require_visible_identifier(self.mark_id, "markId", 128)?,
            evidence_hash: require_sha256(self.evidence_hash, "evidenceHash")?,
            game_day: non_negative_u64(self.game_day, "markGameDay")?,
            price: Price::from_raw(self.price_raw).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "stored commodity mark price is invalid",
                )
            })?,
            unrealized_pnl: Money::from_minor_units(self.unrealized_pnl_minor_units),
        })
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct PositionJson {
    position_id: String,
    account_id: String,
    contract: ContractJson,
    side: String,
    quantity: i64,
    entry_price_raw: i64,
    opened_game_day: i64,
    open_sequence: i64,
    initial_margin_minor_units: i64,
    maintenance_margin_minor_units: i64,
    margin_policy_id: String,
    margin_policy_hash: String,
    initial_margin_ppm: i64,
    maintenance_margin_ppm: i64,
    margin_reservation_id: String,
    open_intent_id: String,
    last_mark: Option<PositionMarkJson>,
}

impl PositionJson {
    fn from_domain(value: &CommodityContractPositionV1) -> ProductResult<Self> {
        Ok(Self {
            position_id: value.position_id.clone(),
            account_id: value.account_id.clone(),
            contract: ContractJson::from_domain(&value.contract)?,
            side: value.side.persisted_name().to_owned(),
            quantity: value.quantity.units(),
            entry_price_raw: value.entry_price.raw(),
            opened_game_day: java_long(value.opened_game_day, "openedGameDay")?,
            open_sequence: java_long(value.open_sequence, "openSequence")?,
            initial_margin_minor_units: value.initial_margin.minor_units(),
            maintenance_margin_minor_units: value.maintenance_margin.minor_units(),
            margin_policy_id: value.margin_policy_id.clone(),
            margin_policy_hash: value.margin_policy_hash.clone(),
            initial_margin_ppm: value.initial_margin_ppm.ppm(),
            maintenance_margin_ppm: value.maintenance_margin_ppm.ppm(),
            margin_reservation_id: value.margin_reservation_id.clone(),
            open_intent_id: value.open_intent_id.clone(),
            last_mark: value
                .last_mark
                .as_ref()
                .map(PositionMarkJson::from_domain)
                .transpose()?,
        })
    }

    fn into_domain(self) -> ProductResult<CommodityContractPositionV1> {
        Ok(CommodityContractPositionV1 {
            position_id: require_visible_identifier(self.position_id, "positionId", 160)?,
            account_id: require_lower_identifier(self.account_id, "accountId", 64)?,
            contract: self.contract.into_domain()?,
            side: side_from_name(&self.side)?,
            quantity: quantity_from_units(self.quantity)?,
            entry_price: Price::from_raw(self.entry_price_raw).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "stored commodity entry price is invalid",
                )
            })?,
            opened_game_day: non_negative_u64(self.opened_game_day, "openedGameDay")?,
            open_sequence: positive_u64(self.open_sequence, "openSequence")?,
            initial_margin: Money::from_minor_units(self.initial_margin_minor_units),
            maintenance_margin: Money::from_minor_units(self.maintenance_margin_minor_units),
            margin_policy_id: require_lower_identifier(
                self.margin_policy_id,
                "marginPolicyId",
                96,
            )?,
            margin_policy_hash: require_sha256(self.margin_policy_hash, "marginPolicyHash")?,
            initial_margin_ppm: RatePpm::from_unit_interval(self.initial_margin_ppm).map_err(
                |_| {
                    error(
                        ProductErrorCode::InvalidPolicy,
                        "stored commodity initial margin ppm is invalid",
                    )
                },
            )?,
            maintenance_margin_ppm: RatePpm::from_unit_interval(self.maintenance_margin_ppm)
                .map_err(|_| {
                    error(
                        ProductErrorCode::InvalidPolicy,
                        "stored commodity maintenance margin ppm is invalid",
                    )
                })?,
            margin_reservation_id: require_visible_identifier(
                self.margin_reservation_id,
                "marginReservationId",
                128,
            )?,
            open_intent_id: require_visible_identifier(self.open_intent_id, "openIntentId", 160)?,
            last_mark: self
                .last_mark
                .map(PositionMarkJson::into_domain)
                .transpose()?,
        })
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct IntentJson {
    intent_id: String,
    ledger_business_key: String,
    kind: String,
    account_id: String,
    contract_instrument_id: String,
    contract_series_id: String,
    commodity: CommodityKeyJson,
    side: String,
    quantity: i64,
    price_raw: i64,
    game_day: i64,
    cash_delta_minor_units: i64,
    margin_delta_minor_units: i64,
    realized_pnl_minor_units: i64,
    fee_minor_units: i64,
    margin_policy_id: String,
    margin_policy_hash: String,
    position_ids: Vec<String>,
    command_hash: String,
    intent_hash: String,
}

impl IntentJson {
    fn from_domain(value: &CommodityCashflowIntentV1) -> ProductResult<Self> {
        Ok(Self {
            intent_id: value.intent_id.clone(),
            ledger_business_key: value.ledger_business_key.clone(),
            kind: value.kind.persisted_name().to_owned(),
            account_id: value.account_id.clone(),
            contract_instrument_id: value.contract_instrument_id.clone(),
            contract_series_id: value.contract_series_id.clone(),
            commodity: CommodityKeyJson::from_domain(&value.commodity),
            side: value.side.persisted_name().to_owned(),
            quantity: value.quantity.units(),
            price_raw: value.price.raw(),
            game_day: java_long(value.game_day, "gameDay")?,
            cash_delta_minor_units: value.cash_delta.minor_units(),
            margin_delta_minor_units: value.margin_delta.minor_units(),
            realized_pnl_minor_units: value.realized_pnl.minor_units(),
            fee_minor_units: value.fee.minor_units(),
            margin_policy_id: value.margin_policy_id.clone(),
            margin_policy_hash: value.margin_policy_hash.clone(),
            position_ids: value.position_ids.clone(),
            command_hash: value.command_hash.clone(),
            intent_hash: value.intent_hash.clone(),
        })
    }

    fn into_domain(self) -> ProductResult<CommodityCashflowIntentV1> {
        let intent = CommodityCashflowIntentV1 {
            intent_id: require_visible_identifier(self.intent_id, "intentId", 160)?,
            ledger_business_key: require_visible_identifier(
                self.ledger_business_key,
                "ledgerBusinessKey",
                256,
            )?,
            kind: kind_from_name(&self.kind)?,
            account_id: require_lower_identifier(self.account_id, "accountId", 64)?,
            contract_instrument_id: require_visible_identifier(
                self.contract_instrument_id,
                "contractInstrumentId",
                160,
            )?,
            contract_series_id: require_lower_identifier(
                self.contract_series_id,
                "contractSeriesId",
                96,
            )?,
            commodity: self.commodity.into_domain()?,
            side: side_from_name(&self.side)?,
            quantity: quantity_from_units(self.quantity)?,
            price: Price::from_raw(self.price_raw).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "stored commodity intent price is invalid",
                )
            })?,
            game_day: non_negative_u64(self.game_day, "gameDay")?,
            cash_delta: Money::from_minor_units(self.cash_delta_minor_units),
            margin_delta: Money::from_minor_units(self.margin_delta_minor_units),
            realized_pnl: Money::from_minor_units(self.realized_pnl_minor_units),
            fee: Money::from_minor_units(self.fee_minor_units),
            margin_policy_id: require_lower_identifier(
                self.margin_policy_id,
                "marginPolicyId",
                96,
            )?,
            margin_policy_hash: require_sha256(self.margin_policy_hash, "marginPolicyHash")?,
            position_ids: self.position_ids,
            command_hash: require_sha256(self.command_hash, "commandHash")?,
            intent_hash: require_sha256(self.intent_hash, "intentHash")?,
        };
        if hash_intent(&intent)? != intent.intent_hash {
            return Err(error(
                ProductErrorCode::InvalidState,
                "stored commodity intent hash mismatch",
            ));
        }
        Ok(intent)
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ReceiptJson {
    kind: String,
    account_id: String,
    client_request_id: String,
    request_key: String,
    command_hash: String,
    intent_id: String,
    affected_position_ids: Vec<String>,
}

impl ReceiptJson {
    fn from_domain(value: &CommodityCommandReceiptV1) -> Self {
        Self {
            kind: value.kind.persisted_name().to_owned(),
            account_id: value.account_id.clone(),
            client_request_id: value.client_request_id.clone(),
            request_key: value.request_key.clone(),
            command_hash: value.command_hash.clone(),
            intent_id: value.intent_id.clone(),
            affected_position_ids: value.affected_position_ids.clone(),
        }
    }

    fn into_domain(
        self,
        intents: &BTreeMap<String, CommodityCashflowIntentV1>,
    ) -> ProductResult<CommodityCommandReceiptV1> {
        let intent = intents.get(&self.intent_id).cloned().ok_or_else(|| {
            error(
                ProductErrorCode::UnknownComponent,
                "commodity receipt references a missing intent",
            )
        })?;
        Ok(CommodityCommandReceiptV1 {
            kind: kind_from_name(&self.kind)?,
            account_id: require_lower_identifier(self.account_id, "accountId", 64)?,
            client_request_id: require_visible_identifier(
                self.client_request_id,
                "clientRequestId",
                128,
            )?,
            request_key: require_internal_key(self.request_key, "requestKey", 256)?,
            command_hash: require_sha256(self.command_hash, "commandHash")?,
            intent_id: require_visible_identifier(self.intent_id, "intentId", 160)?,
            intent,
            affected_position_ids: self.affected_position_ids,
        })
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct MarkJson {
    mark_id: String,
    contract: ContractJson,
    game_day: i64,
    price_raw: i64,
    certified_at_tick: i64,
    valid_until_tick: i64,
    source_id: String,
    source_hash: String,
    evidence_hash: String,
}

impl MarkJson {
    fn from_domain(value: &CommoditySettlementMarkV1) -> ProductResult<Self> {
        Ok(Self {
            mark_id: value.mark_id.clone(),
            contract: ContractJson::from_domain(&value.contract)?,
            game_day: java_long(value.game_day, "markGameDay")?,
            price_raw: value.price.raw(),
            certified_at_tick: java_long(value.certified_at_tick, "certifiedAtTick")?,
            valid_until_tick: java_long(value.valid_until_tick, "validUntilTick")?,
            source_id: value.source_id.clone(),
            source_hash: value.source_hash.clone(),
            evidence_hash: value.evidence_hash.clone(),
        })
    }

    fn into_domain(self) -> ProductResult<CommoditySettlementMarkV1> {
        let mark = CommoditySettlementMarkV1::new(
            self.mark_id,
            self.contract.into_domain()?,
            non_negative_u64(self.game_day, "markGameDay")?,
            Price::from_raw(self.price_raw).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "stored commodity mark price is invalid",
                )
            })?,
            non_negative_u64(self.certified_at_tick, "certifiedAtTick")?,
            non_negative_u64(self.valid_until_tick, "validUntilTick")?,
            self.source_id,
            self.source_hash,
        )?;
        if mark.evidence_hash != self.evidence_hash {
            return Err(error(
                ProductErrorCode::InvalidState,
                "stored commodity mark evidence hash mismatch",
            ));
        }
        Ok(mark)
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ExpiryJson {
    settlement_id: String,
    command_hash: String,
    account_id: String,
    contract: ContractJson,
    final_mark: MarkJson,
    game_day: i64,
    intent_ids: Vec<String>,
    long_quantity: i64,
    short_quantity: i64,
    cash_delta_minor_units: i64,
    margin_release_minor_units: i64,
    realized_pnl_minor_units: i64,
}

impl ExpiryJson {
    fn from_domain(value: &CommodityExpirySettlementV1) -> ProductResult<Self> {
        Ok(Self {
            settlement_id: value.settlement_id.clone(),
            command_hash: value.command_hash.clone(),
            account_id: value.account_id.clone(),
            contract: ContractJson::from_domain(&value.contract)?,
            final_mark: MarkJson::from_domain(&value.final_mark)?,
            game_day: java_long(value.game_day, "gameDay")?,
            intent_ids: value
                .intents
                .iter()
                .map(|intent| intent.intent_id.clone())
                .collect(),
            long_quantity: value.long_quantity.units(),
            short_quantity: value.short_quantity.units(),
            cash_delta_minor_units: value.cash_delta.minor_units(),
            margin_release_minor_units: value.margin_release.minor_units(),
            realized_pnl_minor_units: value.realized_pnl.minor_units(),
        })
    }

    fn into_domain(
        self,
        intents: &BTreeMap<String, CommodityCashflowIntentV1>,
    ) -> ProductResult<CommodityExpirySettlementV1> {
        let mut expiry_intents = Vec::new();
        for intent_id in self.intent_ids {
            expiry_intents.push(intents.get(&intent_id).cloned().ok_or_else(|| {
                error(
                    ProductErrorCode::UnknownComponent,
                    "commodity expiry references a missing intent",
                )
            })?);
        }
        let settlement = CommodityExpirySettlementV1 {
            settlement_id: require_visible_identifier(self.settlement_id, "settlementId", 160)?,
            command_hash: require_sha256(self.command_hash, "commandHash")?,
            account_id: require_lower_identifier(self.account_id, "accountId", 64)?,
            contract: self.contract.into_domain()?,
            final_mark: self.final_mark.into_domain()?,
            game_day: non_negative_u64(self.game_day, "gameDay")?,
            intents: expiry_intents,
            long_quantity: quantity_from_units(self.long_quantity)?,
            short_quantity: quantity_from_units(self.short_quantity)?,
            cash_delta: Money::from_minor_units(self.cash_delta_minor_units),
            margin_release: Money::from_minor_units(self.margin_release_minor_units),
            realized_pnl: Money::from_minor_units(self.realized_pnl_minor_units),
        };
        validate_expiry_totals(&settlement)?;
        Ok(settlement)
    }
}

fn validate_expiry_totals(settlement: &CommodityExpirySettlementV1) -> ProductResult<()> {
    if settlement.final_mark.contract != settlement.contract {
        return Err(error(
            ProductErrorCode::ComponentMismatch,
            "commodity expiry mark contract mismatch",
        ));
    }
    let mut long = 0_i64;
    let mut short = 0_i64;
    let mut cash = Money::zero();
    let mut margin = Money::zero();
    let mut pnl = Money::zero();
    let mut intent_ids = BTreeSet::new();
    for intent in &settlement.intents {
        if intent.kind != CommodityCashflowKindV1::Expiry
            || intent.account_id != settlement.account_id
            || intent.contract_instrument_id != settlement.contract.contract_instrument_id()
            || intent.contract_series_id != settlement.contract.series_id()
            || intent.commodity != *settlement.contract.commodity()
            || intent.price != settlement.final_mark.price
            || intent.game_day != settlement.game_day
            || intent.fee != Money::zero()
        {
            return Err(error(
                ProductErrorCode::ComponentMismatch,
                "commodity expiry intent identity mismatch",
            ));
        }
        let expected_intent_id = format!(
            "commodity-intent-{}",
            &stable_hash(
                &format!(
                    "{}:{}",
                    settlement.command_hash,
                    intent.side.persisted_name()
                ),
                INTENT_HASH_DOMAIN,
            )?[..32]
        );
        if intent.intent_id != expected_intent_id {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity expiry intent identity mismatch",
            ));
        }
        if !intent_ids.insert(intent.intent_id.clone()) {
            return Err(error(
                ProductErrorCode::InvalidState,
                "commodity expiry contains duplicate intents",
            ));
        }
        match intent.side {
            CommodityPositionSideV1::Long => {
                long = long.checked_add(intent.quantity.units()).ok_or_else(|| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "commodity expiry long quantity overflow",
                    )
                })?;
            }
            CommodityPositionSideV1::Short => {
                short = short.checked_add(intent.quantity.units()).ok_or_else(|| {
                    error(
                        ProductErrorCode::InvalidQuantity,
                        "commodity expiry short quantity overflow",
                    )
                })?;
            }
        }
        cash = cash.checked_add(intent.cash_delta).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity expiry cash total overflow",
            )
        })?;
        margin = margin.checked_add(intent.margin_delta).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity expiry margin total overflow",
            )
        })?;
        pnl = pnl.checked_add(intent.realized_pnl).map_err(|_| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity expiry realized PnL total overflow",
            )
        })?;
    }
    if settlement.long_quantity.units() != long
        || settlement.short_quantity.units() != short
        || settlement.cash_delta != cash
        || settlement.margin_release != checked_neg(margin, "expiry margin total")?
        || settlement.realized_pnl != pnl
    {
        return Err(error(
            ProductErrorCode::InvalidState,
            "commodity expiry totals do not match intents",
        ));
    }
    Ok(())
}

fn side_from_name(value: &str) -> ProductResult<CommodityPositionSideV1> {
    match value {
        "LONG" => Ok(CommodityPositionSideV1::Long),
        "SHORT" => Ok(CommodityPositionSideV1::Short),
        _ => Err(error(
            ProductErrorCode::InvalidState,
            "unknown commodity position side",
        )),
    }
}

fn kind_from_name(value: &str) -> ProductResult<CommodityCashflowKindV1> {
    match value {
        "OPEN" => Ok(CommodityCashflowKindV1::Open),
        "CLOSE" => Ok(CommodityCashflowKindV1::Close),
        "EXPIRY" => Ok(CommodityCashflowKindV1::Expiry),
        _ => Err(error(
            ProductErrorCode::InvalidState,
            "unknown commodity cashflow kind",
        )),
    }
}

fn non_negative_u64(value: i64, field: &'static str) -> ProductResult<u64> {
    u64::try_from(value).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            format!("{field} must be non-negative"),
        )
    })
}

fn positive_u64(value: i64, field: &'static str) -> ProductResult<u64> {
    if value <= 0 {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            format!("{field} must be positive"),
        ));
    }
    Ok(value as u64)
}

fn put_unique<T>(
    values: &mut BTreeMap<String, T>,
    key: String,
    value: T,
    diagnostic: &'static str,
) -> ProductResult<()> {
    if values.insert(key, value).is_some() {
        return Err(error(ProductErrorCode::InvalidState, diagnostic));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture_book() -> ProductResult<CommodityContractBookV1> {
        let commodity = CommodityKeyV1::new("vanilla".to_owned(), "ore".to_owned())?;
        let contract_policy = CommodityContractPolicyV1::current_default()?;
        let contract = contract_policy.current_contract(&commodity, 0)?;
        let margin_policy = CommodityMarginPolicyV1::current_default()?;
        let command = CommodityOpenCommandV1::new(
            "tamper-open".to_owned(),
            "acct-tamper".to_owned(),
            contract,
            CommodityPositionSideV1::Long,
            Quantity::from_units(10).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "fixture quantity is invalid",
                )
            })?,
            Price::from_raw(100_000).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "fixture price is invalid",
                )
            })?,
            1,
            Money::from_minor_units(10),
            "margin-tamper".to_owned(),
        )?;
        let mut book = CommodityContractBookV1::empty()?;
        book.open(&command, &contract_policy, &margin_policy)?;
        Ok(book)
    }

    fn assert_position_tamper_rejected(
        mutate: fn(&mut CommodityContractPositionV1),
    ) -> ProductResult<()> {
        let mut book = fixture_book()?;
        let position = book.positions.values_mut().next().ok_or_else(|| {
            error(
                ProductErrorCode::InvalidState,
                "tamper fixture position is missing",
            )
        })?;
        mutate(position);
        book.refresh_hash()?;
        let encoded = encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(book))?;
        assert!(decode_commodity_contract_book(&encoded).is_err());
        Ok(())
    }

    #[test]
    fn semantically_tampered_positions_are_rejected_even_with_recomputed_hash() -> ProductResult<()>
    {
        assert_position_tamper_rejected(|position| {
            position.quantity = Quantity::from_units(9).unwrap_or_default();
        })?;
        assert_position_tamper_rejected(|position| {
            position.entry_price = Price::from_raw(101_000).unwrap_or(position.entry_price);
        })?;
        assert_position_tamper_rejected(|position| {
            position.opened_game_day = 2;
        })?;
        assert_position_tamper_rejected(|position| {
            position.initial_margin =
                Money::from_minor_units(position.initial_margin.minor_units().saturating_add(1));
        })?;
        assert_position_tamper_rejected(|position| {
            position.maintenance_margin = Money::from_minor_units(
                position.maintenance_margin.minor_units().saturating_add(1),
            );
        })?;
        Ok(())
    }

    #[test]
    fn receipt_affected_positions_are_hashed_and_bound_to_intent() -> ProductResult<()> {
        let mut book = fixture_book()?;
        let original_hash = book.state_hash.clone();
        let receipt = book.receipts.values_mut().next().ok_or_else(|| {
            error(
                ProductErrorCode::InvalidState,
                "tamper fixture receipt is missing",
            )
        })?;
        receipt.affected_position_ids = vec!["commodity-position-other".to_owned()];
        let encoded =
            encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(book.clone()))?;
        assert_eq!(book.state_hash, original_hash);
        assert_ne!(hash_book(&book)?, original_hash);
        assert!(decode_commodity_contract_book(&encoded).is_err());

        book.refresh_hash()?;
        let recomputed =
            encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(book))?;
        assert!(decode_commodity_contract_book(&recomputed).is_err());
        Ok(())
    }
}
