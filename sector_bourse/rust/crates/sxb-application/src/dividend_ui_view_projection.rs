//! 原始分红 runtime 视图到玩家 UI 视图的只读投影。
//!
//! 职责：过滤玩家 claim/回执/支付项、计算公告报价可用性、校验状态并稳定排序。
//! 边界：不读取 runtime、不支付、不修改公告、claim、回执或持久化状态。

use std::collections::BTreeSet;

/// 原始公告输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiSourceActionV1 {
    /// 公告稳定 ID。
    pub action_id: String,
    /// 公司稳定 ID。
    pub company_id: String,
    /// 标的稳定 ID。
    pub instrument_id: String,
    /// 公告日。
    pub announce_day: i64,
    /// 股权登记日。
    pub record_day: i64,
    /// 除权日。
    pub ex_day: i64,
    /// 支付日。
    pub pay_day: i64,
    /// 每股金额最小货币单位。
    pub amount_per_share_minor_units: i64,
    /// 公告状态枚举名。
    pub status: String,
}

/// 原始 claim 输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiSourceClaimV1 {
    /// claim ID。
    pub claim_id: String,
    /// 公告 ID。
    pub action_id: String,
    /// 账户 ID。
    pub account_id: String,
    /// 标的 ID。
    pub instrument_id: String,
    /// 正数量。
    pub quantity_units: i64,
    /// RECEIVABLE 或 PAYABLE。
    pub direction: String,
    /// claim 金额最小货币单位。
    pub amount_minor_units: i64,
    /// 股权登记日。
    pub record_day: i64,
}

/// 原始支付回执输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiSourceReceiptV1 {
    /// claim ID。
    pub claim_id: String,
    /// 公告 ID。
    pub action_id: String,
    /// 回执状态名：FAILED、PARTIALLY_PAID 或 PAID。
    pub status: String,
    /// 前次累计已支付金额。
    pub previous_cumulative_paid_minor_units: i64,
    /// 本次支付金额。
    pub payment_amount_minor_units: i64,
    /// 累计已支付金额。
    pub cumulative_paid_minor_units: i64,
    /// 剩余金额。
    pub remaining_amount_minor_units: i64,
    /// 观察日。
    pub observed_day: i64,
}

/// 原始当前支付项输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiSourcePaymentItemV1 {
    /// claim ID。
    pub claim_id: String,
    /// 公告 ID。
    pub action_id: String,
    /// 账户 ID。
    pub account_id: String,
    /// 标的 ID。
    pub instrument_id: String,
    /// RECEIVABLE 或 PAYABLE。
    pub direction: String,
    /// claim 金额。
    pub claim_amount_minor_units: i64,
    /// 累计已支付金额。
    pub cumulative_paid_minor_units: i64,
    /// 剩余金额。
    pub remaining_amount_minor_units: i64,
}

/// 原始分红 runtime 视图。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiSourceViewV1 {
    /// 权威观察序号。
    pub authority_sequence: i64,
    /// 当前服务日。
    pub service_day: i64,
    /// 可选活动场景。
    pub active_scenario: Option<String>,
    /// 公告列表。
    pub actions: Vec<DividendUiSourceActionV1>,
    /// claim 列表。
    pub claims: Vec<DividendUiSourceClaimV1>,
    /// 支付回执列表。
    pub receipts: Vec<DividendUiSourceReceiptV1>,
    /// 当前支付项列表。
    pub payment_items: Vec<DividendUiSourcePaymentItemV1>,
}

/// 投影后的公告行。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiProjectedActionV1 {
    /// 公告稳定 ID。
    pub action_id: String,
    /// 公司稳定 ID。
    pub company_id: String,
    /// 标的稳定 ID。
    pub instrument_id: String,
    /// 公告日。
    pub announce_day: i64,
    /// 股权登记日。
    pub record_day: i64,
    /// 除权日。
    pub ex_day: i64,
    /// 支付日。
    pub pay_day: i64,
    /// 每股金额最小货币单位。
    pub amount_per_share_minor_units: i64,
    /// 公告状态枚举名。
    pub status: String,
    /// 当前是否存在可展示报价。
    pub quote_available: bool,
}

/// 完整玩家分红 UI 视图投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiViewProjectionV1 {
    /// 权威观察序号。
    pub authority_sequence: i64,
    /// 当前服务日。
    pub service_day: i64,
    /// 可选活动场景。
    pub active_scenario: Option<String>,
    /// 稳定排序公告。
    pub actions: Vec<DividendUiProjectedActionV1>,
    /// 仅玩家账户 claim，按 claim ID 排序。
    pub claims: Vec<DividendUiSourceClaimV1>,
    /// 仅玩家 claim 回执，按 claim ID 排序。
    pub receipts: Vec<DividendUiSourceReceiptV1>,
    /// 仅玩家账户支付项，按 action/claim 排序。
    pub payment_items: Vec<DividendUiSourcePaymentItemV1>,
}

/// 分红视图投影拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DividendUiViewProjectionErrorV1 {
    /// 账户、场景、ID 或报价标的不合法。
    InvalidIdentity,
    /// 日期、数量或金额为负。
    InvalidNumber,
    /// 公告日期顺序或金额非法。
    InvalidAction,
    /// 公告、方向或回执状态未知。
    InvalidStatus,
}

impl DividendUiViewProjectionErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidIdentity => "SXB-DIVIDEND-VIEW-IDENTITY",
            Self::InvalidNumber => "SXB-DIVIDEND-VIEW-NUMBER",
            Self::InvalidAction => "SXB-DIVIDEND-VIEW-ACTION",
            Self::InvalidStatus => "SXB-DIVIDEND-VIEW-STATUS",
        }
    }
}

/// 将原始 runtime 视图投影为按玩家账户和报价可见性筛选后的 UI 视图。
pub fn project_dividend_ui_view(
    account_id: &str,
    quoted_instrument_ids: &[String],
    source: &DividendUiSourceViewV1,
) -> Result<DividendUiViewProjectionV1, DividendUiViewProjectionErrorV1> {
    let account_id = require_identity(account_id)?;
    if source.authority_sequence < 0 || source.service_day < 0 {
        return Err(DividendUiViewProjectionErrorV1::InvalidNumber);
    }
    if let Some(scenario) = source.active_scenario.as_deref() {
        require_identity(scenario)?;
    }
    let mut quoted = BTreeSet::new();
    for value in quoted_instrument_ids {
        let checked = require_identity(value)?;
        if checked.len() > 128 || !quoted.insert(checked.to_owned()) {
            return Err(DividendUiViewProjectionErrorV1::InvalidIdentity);
        }
    }
    let mut action_ids = BTreeSet::new();
    let mut actions = Vec::with_capacity(source.actions.len());
    for action in &source.actions {
        require_identity(&action.action_id)?;
        require_identity(&action.company_id)?;
        require_identity(&action.instrument_id)?;
        if !action_ids.insert(action.action_id.as_str()) {
            return Err(DividendUiViewProjectionErrorV1::InvalidIdentity);
        }
        if action.announce_day < 0
            || action.record_day < 0
            || action.ex_day < 0
            || action.pay_day < 0
        {
            return Err(DividendUiViewProjectionErrorV1::InvalidNumber);
        }
        if action.announce_day > action.record_day
            || action.record_day >= action.ex_day
            || action.ex_day > action.pay_day
            || action.amount_per_share_minor_units <= 0
        {
            return Err(DividendUiViewProjectionErrorV1::InvalidAction);
        }
        if !matches!(
            action.status.as_str(),
            "ANNOUNCED" | "RECORDED" | "PAYABLE" | "PAID" | "CANCELLED"
        ) {
            return Err(DividendUiViewProjectionErrorV1::InvalidStatus);
        }
        actions.push(DividendUiProjectedActionV1 {
            action_id: action.action_id.clone(),
            company_id: action.company_id.clone(),
            instrument_id: action.instrument_id.clone(),
            announce_day: action.announce_day,
            record_day: action.record_day,
            ex_day: action.ex_day,
            pay_day: action.pay_day,
            amount_per_share_minor_units: action.amount_per_share_minor_units,
            status: action.status.clone(),
            quote_available: quoted.contains(action.instrument_id.as_str()),
        });
    }
    actions.sort_by(|left, right| left.action_id.cmp(&right.action_id));

    let mut claim_ids = BTreeSet::new();
    let mut player_claim_ids = BTreeSet::new();
    let mut claims = Vec::new();
    for claim in &source.claims {
        require_identity(&claim.claim_id)?;
        require_identity(&claim.action_id)?;
        require_identity(&claim.account_id)?;
        require_identity(&claim.instrument_id)?;
        if !claim_ids.insert(claim.claim_id.as_str()) {
            return Err(DividendUiViewProjectionErrorV1::InvalidIdentity);
        }
        if claim.quantity_units <= 0 || claim.amount_minor_units <= 0 || claim.record_day < 0 {
            return Err(DividendUiViewProjectionErrorV1::InvalidNumber);
        }
        if !matches!(claim.direction.as_str(), "RECEIVABLE" | "PAYABLE") {
            return Err(DividendUiViewProjectionErrorV1::InvalidStatus);
        }
        if claim.account_id == account_id {
            player_claim_ids.insert(claim.claim_id.as_str());
            claims.push(claim.clone());
        }
    }
    claims.sort_by(|left, right| left.claim_id.cmp(&right.claim_id));

    let mut receipt_ids = BTreeSet::new();
    let mut receipts = Vec::new();
    for receipt in &source.receipts {
        require_identity(&receipt.claim_id)?;
        require_identity(&receipt.action_id)?;
        if !receipt_ids.insert(receipt.claim_id.as_str()) {
            return Err(DividendUiViewProjectionErrorV1::InvalidIdentity);
        }
        if receipt.previous_cumulative_paid_minor_units < 0
            || receipt.payment_amount_minor_units < 0
            || receipt.cumulative_paid_minor_units < 0
            || receipt.remaining_amount_minor_units < 0
            || receipt.observed_day < 0
        {
            return Err(DividendUiViewProjectionErrorV1::InvalidNumber);
        }
        if !matches!(
            receipt.status.as_str(),
            "FAILED" | "PARTIALLY_PAID" | "PAID"
        ) {
            return Err(DividendUiViewProjectionErrorV1::InvalidStatus);
        }
        if player_claim_ids.contains(receipt.claim_id.as_str()) {
            receipts.push(receipt.clone());
        }
    }
    receipts.sort_by(|left, right| left.claim_id.cmp(&right.claim_id));

    let mut payment_keys = BTreeSet::new();
    let mut payment_items = Vec::new();
    for item in &source.payment_items {
        require_identity(&item.claim_id)?;
        require_identity(&item.action_id)?;
        require_identity(&item.account_id)?;
        require_identity(&item.instrument_id)?;
        let key = format!("{}\0{}", item.action_id, item.claim_id);
        if !payment_keys.insert(key) {
            return Err(DividendUiViewProjectionErrorV1::InvalidIdentity);
        }
        if item.claim_amount_minor_units <= 0
            || item.cumulative_paid_minor_units < 0
            || item.remaining_amount_minor_units <= 0
        {
            return Err(DividendUiViewProjectionErrorV1::InvalidNumber);
        }
        if !matches!(item.direction.as_str(), "RECEIVABLE" | "PAYABLE") {
            return Err(DividendUiViewProjectionErrorV1::InvalidStatus);
        }
        if item.account_id == account_id {
            payment_items.push(item.clone());
        }
    }
    payment_items.sort_by(|left, right| {
        left.action_id
            .cmp(&right.action_id)
            .then_with(|| left.claim_id.cmp(&right.claim_id))
    });

    Ok(DividendUiViewProjectionV1 {
        authority_sequence: source.authority_sequence,
        service_day: source.service_day,
        active_scenario: source.active_scenario.clone(),
        actions,
        claims,
        receipts,
        payment_items,
    })
}

fn require_identity(value: &str) -> Result<&str, DividendUiViewProjectionErrorV1> {
    if value.chars().any(char::is_control) {
        return Err(DividendUiViewProjectionErrorV1::InvalidIdentity);
    }
    let checked = value.trim();
    if checked.is_empty() {
        return Err(DividendUiViewProjectionErrorV1::InvalidIdentity);
    }
    Ok(checked)
}

#[cfg(test)]
mod tests {
    use super::{
        project_dividend_ui_view, DividendUiSourceActionV1, DividendUiSourceClaimV1,
        DividendUiSourcePaymentItemV1, DividendUiSourceReceiptV1, DividendUiSourceViewV1,
    };

    fn view() -> DividendUiSourceViewV1 {
        DividendUiSourceViewV1 {
            authority_sequence: 9,
            service_day: 5,
            active_scenario: Some("scenario-a".to_owned()),
            actions: vec![action("b", "equity:b"), action("a", "equity:a")],
            claims: vec![
                claim("claim-b", "b", "account-other"),
                claim("claim-a", "a", "account-a"),
            ],
            receipts: vec![
                DividendUiSourceReceiptV1 {
                    claim_id: "claim-b".to_owned(),
                    action_id: "b".to_owned(),
                    status: "PAID".to_owned(),
                    previous_cumulative_paid_minor_units: 0,
                    payment_amount_minor_units: 100,
                    cumulative_paid_minor_units: 100,
                    remaining_amount_minor_units: 0,
                    observed_day: 5,
                },
                DividendUiSourceReceiptV1 {
                    claim_id: "claim-a".to_owned(),
                    action_id: "a".to_owned(),
                    status: "PARTIALLY_PAID".to_owned(),
                    previous_cumulative_paid_minor_units: 0,
                    payment_amount_minor_units: 50,
                    cumulative_paid_minor_units: 50,
                    remaining_amount_minor_units: 50,
                    observed_day: 5,
                },
            ],
            payment_items: vec![
                item("claim-b", "b", "account-other"),
                item("claim-a", "a", "account-a"),
            ],
        }
    }

    #[test]
    fn filters_player_claims_receipts_and_items_and_sorts_ids() {
        let projected = project_dividend_ui_view("account-a", &["equity-a".to_owned()], &view())
            .expect("projection");
        assert_eq!(projected.actions[0].action_id, "a");
        assert!(!projected.actions[0].quote_available);
        assert_eq!(projected.actions[1].action_id, "b");
        assert_eq!(projected.claims.len(), 1);
        assert_eq!(projected.claims[0].claim_id, "claim-a");
        assert_eq!(projected.receipts.len(), 1);
        assert_eq!(projected.receipts[0].claim_id, "claim-a");
        assert_eq!(projected.payment_items.len(), 1);
        assert_eq!(projected.payment_items[0].claim_id, "claim-a");
    }

    #[test]
    fn marks_exact_quoted_instrument_and_rejects_invalid_action_order() {
        let quoted = project_dividend_ui_view("account-a", &["equity:a".to_owned()], &view())
            .expect("quoted");
        assert!(quoted.actions[0].quote_available);
        let mut invalid = view();
        invalid.actions[0].pay_day = 1;
        assert!(project_dividend_ui_view("account-a", &[], &invalid).is_err());
    }

    fn action(id: &str, instrument: &str) -> DividendUiSourceActionV1 {
        DividendUiSourceActionV1 {
            action_id: id.to_owned(),
            company_id: "company-a".to_owned(),
            instrument_id: instrument.to_owned(),
            announce_day: 0,
            record_day: 1,
            ex_day: 2,
            pay_day: 5,
            amount_per_share_minor_units: 100,
            status: "PAYABLE".to_owned(),
        }
    }

    fn claim(id: &str, action_id: &str, account_id: &str) -> DividendUiSourceClaimV1 {
        DividendUiSourceClaimV1 {
            claim_id: id.to_owned(),
            action_id: action_id.to_owned(),
            account_id: account_id.to_owned(),
            instrument_id: "equity:a".to_owned(),
            quantity_units: 2,
            direction: "RECEIVABLE".to_owned(),
            amount_minor_units: 100,
            record_day: 1,
        }
    }

    fn item(id: &str, action_id: &str, account_id: &str) -> DividendUiSourcePaymentItemV1 {
        DividendUiSourcePaymentItemV1 {
            claim_id: id.to_owned(),
            action_id: action_id.to_owned(),
            account_id: account_id.to_owned(),
            instrument_id: "equity:a".to_owned(),
            direction: "RECEIVABLE".to_owned(),
            claim_amount_minor_units: 100,
            cumulative_paid_minor_units: 50,
            remaining_amount_minor_units: 50,
        }
    }
}
