//! 商品合约现金流 intent 到复式账本交易的确定性映射。
//!
//! 该模块不提交账本，也不修改商品 book。商品 intent 不携带合约乘数，因此账本只记录保证金、
//! 费用和已实现盈亏；合约名义敞口由 `sxb-products` 的持仓 book 持有，不能在这里猜测 Long/Short
//! position 金额。

use sxb_canonical::CanonicalWriter;
use sxb_ledger::{
    AccountCode, LedgerError, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_products::{CommodityCashflowIntentV1, CommodityCashflowKindV1, CommodityPositionSideV1};
use sxb_types::Money;

const BINDING_HASH_DOMAIN: &str = "SXB_COMMODITY_CASHFLOW_LEDGER_BINDING_V1";

/// 商品现金流账本映射失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum CommodityCashflowLedgerErrorCodeV1 {
    /// intent 身份、方向、时间或经济字段不闭合。
    InvalidIntent,
    /// 金额或保证金变化溢出。
    Overflow,
    /// 账本交易或分录构造失败。
    LedgerRejected,
}

/// 商品现金流账本映射的结构化失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityCashflowLedgerErrorV1 {
    code: CommodityCashflowLedgerErrorCodeV1,
    diagnostic: String,
}

impl CommodityCashflowLedgerErrorV1 {
    fn new(code: CommodityCashflowLedgerErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> CommodityCashflowLedgerErrorCodeV1 {
        self.code
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl std::fmt::Display for CommodityCashflowLedgerErrorV1 {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl std::error::Error for CommodityCashflowLedgerErrorV1 {}

/// 已构造且可提交的商品现金流账本计划。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityCashflowLedgerPlanV1 {
    transaction: LedgerTransaction,
    binding_hash: String,
    cash_delta: Money,
    margin_delta: Money,
    realized_pnl: Money,
    fee: Money,
}

impl CommodityCashflowLedgerPlanV1 {
    /// 返回平衡账本交易。
    #[must_use]
    pub const fn transaction(&self) -> &LedgerTransaction {
        &self.transaction
    }

    /// 返回 intent 与交易身份绑定哈希。
    #[must_use]
    pub fn binding_hash(&self) -> &str {
        &self.binding_hash
    }

    /// 返回 intent 声明的现金变化。
    #[must_use]
    pub const fn cash_delta(&self) -> Money {
        self.cash_delta
    }

    /// 返回保证金占用或释放；开仓为正，平仓/到期为负。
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
}

/// 把商品现金流 intent 映射为平衡账本交易。
pub fn commodity_cashflow_transaction(
    intent: &CommodityCashflowIntentV1,
) -> Result<CommodityCashflowLedgerPlanV1, CommodityCashflowLedgerErrorV1> {
    validate_intent(intent)?;
    let binding_hash = binding_hash(intent)?;
    let mut postings = Vec::with_capacity(6);
    match intent.kind() {
        CommodityCashflowKindV1::Open => {
            let margin = intent.margin_delta();
            postings.push(
                LedgerPosting::new(
                    AccountCode::CashReservedOrder,
                    margin,
                    Money::zero(),
                    None,
                    None,
                    None,
                    None,
                    Some("commodity-margin-open".to_owned()),
                )
                .map_err(ledger_error)?,
            );
            postings.push(
                LedgerPosting::new(
                    AccountCode::CashFree,
                    Money::zero(),
                    margin,
                    None,
                    None,
                    None,
                    None,
                    Some("commodity-margin-open".to_owned()),
                )
                .map_err(ledger_error)?,
            );
            if intent.fee().minor_units() > 0 {
                postings.push(
                    LedgerPosting::new(
                        AccountCode::FeeExpense,
                        intent.fee(),
                        Money::zero(),
                        None,
                        None,
                        None,
                        None,
                        Some("commodity-fee-open".to_owned()),
                    )
                    .map_err(ledger_error)?,
                );
                postings.push(
                    LedgerPosting::new(
                        AccountCode::CashFree,
                        Money::zero(),
                        intent.fee(),
                        None,
                        None,
                        None,
                        None,
                        Some("commodity-fee-open".to_owned()),
                    )
                    .map_err(ledger_error)?,
                );
            }
        }
        CommodityCashflowKindV1::Close | CommodityCashflowKindV1::Expiry => {
            let margin_release = checked_neg(intent.margin_delta(), "commodity margin release")?;
            postings.push(
                LedgerPosting::new(
                    AccountCode::CashFree,
                    margin_release,
                    Money::zero(),
                    None,
                    None,
                    None,
                    None,
                    Some("commodity-margin-release".to_owned()),
                )
                .map_err(ledger_error)?,
            );
            postings.push(
                LedgerPosting::new(
                    AccountCode::CashReservedOrder,
                    Money::zero(),
                    margin_release,
                    None,
                    None,
                    None,
                    None,
                    Some("commodity-margin-release".to_owned()),
                )
                .map_err(ledger_error)?,
            );
            match intent.realized_pnl().minor_units().cmp(&0) {
                std::cmp::Ordering::Greater => {
                    postings.push(
                        LedgerPosting::new(
                            AccountCode::CashFree,
                            intent.realized_pnl(),
                            Money::zero(),
                            None,
                            None,
                            None,
                            None,
                            Some("commodity-pnl-settlement".to_owned()),
                        )
                        .map_err(ledger_error)?,
                    );
                    postings.push(
                        LedgerPosting::new(
                            AccountCode::RealizedPnl,
                            Money::zero(),
                            intent.realized_pnl(),
                            None,
                            None,
                            None,
                            None,
                            Some("commodity-pnl-settlement".to_owned()),
                        )
                        .map_err(ledger_error)?,
                    );
                }
                std::cmp::Ordering::Less => {
                    let loss = checked_neg(intent.realized_pnl(), "commodity realized loss")?;
                    postings.push(
                        LedgerPosting::new(
                            AccountCode::RealizedPnl,
                            loss,
                            Money::zero(),
                            None,
                            None,
                            None,
                            None,
                            Some("commodity-pnl-settlement".to_owned()),
                        )
                        .map_err(ledger_error)?,
                    );
                    postings.push(
                        LedgerPosting::new(
                            AccountCode::CashFree,
                            Money::zero(),
                            loss,
                            None,
                            None,
                            None,
                            None,
                            Some("commodity-pnl-settlement".to_owned()),
                        )
                        .map_err(ledger_error)?,
                    );
                }
                std::cmp::Ordering::Equal => {}
            }
            if intent.fee().minor_units() > 0 {
                postings.push(
                    LedgerPosting::new(
                        AccountCode::FeeExpense,
                        intent.fee(),
                        Money::zero(),
                        None,
                        None,
                        None,
                        None,
                        Some("commodity-fee-close".to_owned()),
                    )
                    .map_err(ledger_error)?,
                );
                postings.push(
                    LedgerPosting::new(
                        AccountCode::CashFree,
                        Money::zero(),
                        intent.fee(),
                        None,
                        None,
                        None,
                        None,
                        Some("commodity-fee-close".to_owned()),
                    )
                    .map_err(ledger_error)?,
                );
            }
        }
    }
    let transaction = LedgerTransaction::new(
        format!("commodity-cashflow-{}", &binding_hash[..32]),
        intent.account_id().to_owned(),
        intent.ledger_business_key().to_owned(),
        intent.game_day(),
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(intent.intent_id().to_owned()),
        Some(format!("sector_bourse.commodity-cashflow/{binding_hash}")),
        None,
        None,
        postings,
    )
    .map_err(ledger_error)?;
    Ok(CommodityCashflowLedgerPlanV1 {
        transaction,
        binding_hash,
        cash_delta: intent.cash_delta(),
        margin_delta: intent.margin_delta(),
        realized_pnl: intent.realized_pnl(),
        fee: intent.fee(),
    })
}

/// 校验一笔已存在交易是否精确等于 intent 的规范映射。
pub fn validate_commodity_cashflow_transaction(
    intent: &CommodityCashflowIntentV1,
    transaction: &LedgerTransaction,
) -> Result<(), CommodityCashflowLedgerErrorV1> {
    let expected = commodity_cashflow_transaction(intent)?;
    if expected.transaction != *transaction {
        return Err(CommodityCashflowLedgerErrorV1::new(
            CommodityCashflowLedgerErrorCodeV1::InvalidIntent,
            "commodity cashflow transaction differs from its intent binding",
        ));
    }
    Ok(())
}

fn validate_intent(
    intent: &CommodityCashflowIntentV1,
) -> Result<(), CommodityCashflowLedgerErrorV1> {
    require_visible(intent.intent_id(), "intentId", 160)?;
    require_visible(intent.account_id(), "accountId", 64)?;
    require_visible(intent.contract_instrument_id(), "contractInstrumentId", 160)?;
    require_lower(intent.contract_series_id(), "contractSeriesId", 96)?;
    require_visible(intent.commodity().source_mod_id(), "sourceModId", 128)?;
    require_visible(intent.commodity().commodity_id(), "commodityId", 160)?;
    require_lower(intent.margin_policy_id(), "marginPolicyId", 96)?;
    require_sha256(intent.margin_policy_hash(), "marginPolicyHash")?;
    require_sha256(intent.command_hash(), "commandHash")?;
    require_sha256(intent.intent_hash(), "intentHash")?;
    if intent.ledger_business_key()
        != format!("sector_bourse.commodity-contract/{}", intent.intent_id())
    {
        return Err(invalid("commodity ledger business key is not canonical"));
    }
    if intent.quantity().units() <= 0 {
        return Err(invalid("commodity intent quantity must be positive"));
    }
    if intent.position_ids().is_empty() {
        return Err(invalid(
            "commodity intent must reference at least one position",
        ));
    }
    let mut position_ids = std::collections::BTreeSet::new();
    for position_id in intent.position_ids() {
        require_visible(position_id, "positionId", 160)?;
        if !position_ids.insert(position_id) {
            return Err(invalid("commodity intent contains duplicate position ids"));
        }
    }
    validate_amounts(
        intent.kind(),
        intent.cash_delta(),
        intent.margin_delta(),
        intent.realized_pnl(),
        intent.fee(),
    )?;
    match intent.side() {
        CommodityPositionSideV1::Long | CommodityPositionSideV1::Short => {}
    }
    Ok(())
}

fn validate_amounts(
    kind: CommodityCashflowKindV1,
    cash_delta: Money,
    margin_delta: Money,
    realized_pnl: Money,
    fee: Money,
) -> Result<(), CommodityCashflowLedgerErrorV1> {
    if fee.minor_units() < 0 || margin_delta.minor_units() == 0 {
        return Err(invalid("commodity intent amount ranges are invalid"));
    }
    match kind {
        CommodityCashflowKindV1::Open => {
            if realized_pnl != Money::zero()
                || margin_delta.minor_units() <= 0
                || cash_delta != checked_neg(fee, "commodity open fee")?
            {
                return Err(invalid(
                    "commodity open cash, fee or margin does not reconcile",
                ));
            }
        }
        CommodityCashflowKindV1::Close | CommodityCashflowKindV1::Expiry => {
            if margin_delta.minor_units() >= 0
                || cash_delta
                    != realized_pnl.checked_sub(fee).map_err(|_| {
                        CommodityCashflowLedgerErrorV1::new(
                            CommodityCashflowLedgerErrorCodeV1::Overflow,
                            "commodity settlement cashflow overflow",
                        )
                    })?
            {
                return Err(invalid(
                    "commodity close/expiry cash, fee or margin does not reconcile",
                ));
            }
        }
    }
    Ok(())
}

fn binding_hash(
    intent: &CommodityCashflowIntentV1,
) -> Result<String, CommodityCashflowLedgerErrorV1> {
    let mut writer = CanonicalWriter::new(BINDING_HASH_DOMAIN).map_err(canonical_error)?;
    text(&mut writer, intent.intent_id())?;
    text(&mut writer, intent.ledger_business_key())?;
    text(&mut writer, intent.kind().persisted_name())?;
    text(&mut writer, intent.account_id())?;
    text(&mut writer, intent.contract_instrument_id())?;
    text(&mut writer, intent.contract_series_id())?;
    text(&mut writer, intent.commodity().source_mod_id())?;
    text(&mut writer, intent.commodity().commodity_id())?;
    text(&mut writer, intent.side().persisted_name())?;
    number(&mut writer, intent.quantity().units())?;
    number(&mut writer, intent.price().raw())?;
    number(&mut writer, intent.game_day())?;
    number(&mut writer, intent.cash_delta().minor_units())?;
    number(&mut writer, intent.margin_delta().minor_units())?;
    number(&mut writer, intent.realized_pnl().minor_units())?;
    number(&mut writer, intent.fee().minor_units())?;
    text(&mut writer, intent.margin_policy_id())?;
    text(&mut writer, intent.margin_policy_hash())?;
    number(&mut writer, intent.position_ids().len())?;
    for position_id in intent.position_ids() {
        text(&mut writer, position_id)?;
    }
    text(&mut writer, intent.command_hash())?;
    text(&mut writer, intent.intent_hash())?;
    Ok(writer.finish_hex())
}

fn checked_neg(
    value: Money,
    diagnostic: &'static str,
) -> Result<Money, CommodityCashflowLedgerErrorV1> {
    value
        .minor_units()
        .checked_neg()
        .map(Money::from_minor_units)
        .ok_or_else(|| {
            CommodityCashflowLedgerErrorV1::new(
                CommodityCashflowLedgerErrorCodeV1::Overflow,
                diagnostic,
            )
        })
}

fn require_visible(
    value: &str,
    field: &'static str,
    maximum: usize,
) -> Result<(), CommodityCashflowLedgerErrorV1> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(invalid(format!(
            "{field} must be bounded visible ASCII without spaces"
        )));
    }
    Ok(())
}

fn require_lower(
    value: &str,
    field: &'static str,
    maximum: usize,
) -> Result<(), CommodityCashflowLedgerErrorV1> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| {
            byte.is_ascii_lowercase() || byte.is_ascii_digit() || matches!(byte, b'-' | b'.' | b'_')
        })
    {
        return Err(invalid(format!(
            "{field} must be a bounded lowercase identifier"
        )));
    }
    Ok(())
}

fn require_sha256(value: &str, field: &'static str) -> Result<(), CommodityCashflowLedgerErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(invalid(format!("{field} must be lower-case SHA-256")));
    }
    Ok(())
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), CommodityCashflowLedgerErrorV1> {
    writer.text(value).map_err(canonical_error)
}

fn number<T: ToString>(
    writer: &mut CanonicalWriter,
    value: T,
) -> Result<(), CommodityCashflowLedgerErrorV1> {
    text(writer, &value.to_string())
}

fn canonical_error(value: sxb_canonical::CanonicalError) -> CommodityCashflowLedgerErrorV1 {
    CommodityCashflowLedgerErrorV1::new(
        CommodityCashflowLedgerErrorCodeV1::InvalidIntent,
        format!("commodity cashflow canonical encoding failed: {value}"),
    )
}

fn ledger_error(error: LedgerError) -> CommodityCashflowLedgerErrorV1 {
    CommodityCashflowLedgerErrorV1::new(
        CommodityCashflowLedgerErrorCodeV1::LedgerRejected,
        error.to_string(),
    )
}

fn invalid(diagnostic: impl Into<String>) -> CommodityCashflowLedgerErrorV1 {
    CommodityCashflowLedgerErrorV1::new(
        CommodityCashflowLedgerErrorCodeV1::InvalidIntent,
        diagnostic,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn negative_amounts_and_overflow_fail_closed() {
        assert_eq!(
            validate_amounts(
                CommodityCashflowKindV1::Open,
                Money::from_minor_units(1),
                Money::from_minor_units(-1),
                Money::zero(),
                Money::zero(),
            )
            .map_err(|error| error.code()),
            Err(CommodityCashflowLedgerErrorCodeV1::InvalidIntent)
        );
        assert_eq!(
            validate_amounts(
                CommodityCashflowKindV1::Close,
                Money::from_minor_units(1),
                Money::from_minor_units(-1),
                Money::from_minor_units(i64::MIN),
                Money::from_minor_units(1),
            )
            .map_err(|error| error.code()),
            Err(CommodityCashflowLedgerErrorCodeV1::Overflow)
        );
        assert_eq!(
            checked_neg(Money::from_minor_units(i64::MIN), "overflow")
                .map_err(|error| error.code()),
            Err(CommodityCashflowLedgerErrorCodeV1::Overflow)
        );
    }
}
