//! 玩家分红页状态与支付项只读投影。
//!
//! 职责：判断空状态、选中公告优先排序、可支付条件和稳定支付原因码。
//! 边界：只处理不可变 UI 输入，不读取 runtime、不执行支付，也不生成公告或回执。

use std::collections::{BTreeMap, BTreeSet};

/// 分红页可见状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DividendUiStateV1 {
    /// runtime 视图缺失。
    NoRuntime,
    /// 没有公告。
    NoAnnouncements,
    /// 没有可用报价或没有可支付的支付项。
    NoQuotes,
    /// 没有玩家 claim。
    NoClaims,
    /// 尚未到下一支付日。
    NotPayDay,
    /// 支付项列表为空。
    NoPayableItems,
    /// 至少一个支付项当前可支付。
    Ready,
}

impl DividendUiStateV1 {
    /// 返回稳定 ABI 枚举名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::NoRuntime => "NO_RUNTIME",
            Self::NoAnnouncements => "NO_ANNOUNCEMENTS",
            Self::NoQuotes => "NO_QUOTES",
            Self::NoClaims => "NO_CLAIMS",
            Self::NotPayDay => "NOT_PAY_DAY",
            Self::NoPayableItems => "NO_PAYABLE_ITEMS",
            Self::Ready => "READY",
        }
    }
}

/// 公告最小输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiActionInputV1 {
    /// 公告稳定 ID。
    pub action_id: String,
    /// 支付日。
    pub pay_day: i64,
    /// 公告状态：ANNOUNCED/RECORDED/PAYABLE/PAID/CANCELLED。
    pub status: String,
    /// 当前是否存在可展示报价。
    pub quote_available: bool,
}

/// 玩家 claim 最小输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiClaimInputV1 {
    /// claim 稳定 ID。
    pub claim_id: String,
}

/// 支付回执最小输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiReceiptInputV1 {
    /// 对应 claim ID。
    pub claim_id: String,
    /// 回执状态名：FAILED、PARTIALLY_PAID 或 PAID。
    pub status: String,
}

/// 当前支付项最小输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiPaymentItemInputV1 {
    /// 对应 claim ID。
    pub claim_id: String,
    /// 对应公告 ID。
    pub action_id: String,
    /// 剩余金额最小货币单位。
    pub remaining_amount_minor_units: i64,
}

/// 完整分红 UI 输入；`None` 表示 runtime 视图缺失。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiProjectionInputV1 {
    /// 当前服务日。
    pub service_day: i64,
    /// 公告列表。
    pub actions: Vec<DividendUiActionInputV1>,
    /// 玩家 claim 列表。
    pub claims: Vec<DividendUiClaimInputV1>,
    /// 支付回执列表。
    pub receipts: Vec<DividendUiReceiptInputV1>,
    /// 当前支付项列表。
    pub payment_items: Vec<DividendUiPaymentItemInputV1>,
}

/// 一个支付项的可支付投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiPaymentProjectionV1 {
    /// 对应 claim ID。
    pub claim_id: String,
    /// 对应公告 ID。
    pub action_id: String,
    /// 当前是否可执行支付。
    pub can_pay: bool,
    /// 稳定支付原因码。
    pub reason_code: String,
}

/// 分红页完整只读投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendUiProjectionV1 {
    /// 页面状态。
    pub state: DividendUiStateV1,
    /// 按选中公告优先后的公告 ID 顺序。
    pub action_ids: Vec<String>,
    /// 应显示的 claim ID 顺序。
    pub claim_ids: Vec<String>,
    /// 应显示的 receipt ID 顺序。
    pub receipt_ids: Vec<String>,
    /// 应显示的支付项投影。
    pub payments: Vec<DividendUiPaymentProjectionV1>,
}

/// 分红 UI 投影拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DividendUiProjectionErrorV1 {
    /// 服务日或支付日为负。
    InvalidDay,
    /// 公告、claim 或回执 ID 为空或重复。
    InvalidIdentity,
    /// 公告状态或回执状态未知。
    InvalidStatus,
}

impl DividendUiProjectionErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidDay => "SXB-DIVIDEND-UI-DAY",
            Self::InvalidIdentity => "SXB-DIVIDEND-UI-IDENTITY",
            Self::InvalidStatus => "SXB-DIVIDEND-UI-STATUS",
        }
    }
}

/// 投影分红页；`view` 为 `None` 时返回明确 NO_RUNTIME。
pub fn project_dividend_ui(
    view: Option<&DividendUiProjectionInputV1>,
    selected_action_id: Option<&str>,
) -> Result<DividendUiProjectionV1, DividendUiProjectionErrorV1> {
    let Some(view) = view else {
        return Ok(empty(DividendUiStateV1::NoRuntime));
    };
    if view.service_day < 0 {
        return Err(DividendUiProjectionErrorV1::InvalidDay);
    }
    validate_view(view)?;
    if view.actions.is_empty() {
        return Ok(empty(DividendUiStateV1::NoAnnouncements));
    }
    let any_quoted = view.actions.iter().any(|action| action.quote_available);
    let all_claim_ids = view
        .claims
        .iter()
        .map(|claim| claim.claim_id.clone())
        .collect::<Vec<_>>();
    let all_receipt_ids = view
        .receipts
        .iter()
        .map(|receipt| receipt.claim_id.clone())
        .collect::<Vec<_>>();
    if !any_quoted {
        return Ok(DividendUiProjectionV1 {
            state: DividendUiStateV1::NoQuotes,
            action_ids: view
                .actions
                .iter()
                .map(|action| action.action_id.clone())
                .collect(),
            claim_ids: all_claim_ids,
            receipt_ids: all_receipt_ids,
            payments: Vec::new(),
        });
    }
    let ordered_actions = selected_first(&view.actions, selected_action_id);
    let action_ids = ordered_actions
        .iter()
        .map(|action| action.action_id.clone())
        .collect::<Vec<_>>();
    if view.claims.is_empty() {
        return Ok(DividendUiProjectionV1 {
            state: DividendUiStateV1::NoClaims,
            action_ids,
            claim_ids: all_claim_ids,
            receipt_ids: all_receipt_ids,
            payments: Vec::new(),
        });
    }
    if view.payment_items.is_empty() {
        let next_pay_day = next_pay_day(&view.actions);
        return Ok(DividendUiProjectionV1 {
            state: if next_pay_day >= 0 && view.service_day < next_pay_day {
                DividendUiStateV1::NotPayDay
            } else {
                DividendUiStateV1::NoPayableItems
            },
            action_ids,
            claim_ids: all_claim_ids,
            receipt_ids: all_receipt_ids,
            payments: Vec::new(),
        });
    }
    let actions_by_id = view
        .actions
        .iter()
        .map(|action| (action.action_id.as_str(), action))
        .collect::<BTreeMap<_, _>>();
    let receipts_by_claim = view
        .receipts
        .iter()
        .map(|receipt| (receipt.claim_id.as_str(), receipt))
        .collect::<BTreeMap<_, _>>();
    let mut payments = Vec::new();
    let mut any_payable = false;
    for item in &view.payment_items {
        let action = actions_by_id.get(item.action_id.as_str()).copied();
        let receipt = receipts_by_claim.get(item.claim_id.as_str()).copied();
        let can_pay = item.remaining_amount_minor_units > 0
            && action.is_some_and(|action| action.quote_available)
            && receipt.is_none_or(|receipt| receipt.status != "PAID");
        any_payable |= can_pay;
        payments.push(DividendUiPaymentProjectionV1 {
            claim_id: item.claim_id.clone(),
            action_id: item.action_id.clone(),
            can_pay,
            reason_code: payment_reason(item, receipt, action).to_owned(),
        });
    }
    Ok(DividendUiProjectionV1 {
        state: if any_payable {
            DividendUiStateV1::Ready
        } else {
            DividendUiStateV1::NoQuotes
        },
        action_ids,
        claim_ids: all_claim_ids,
        receipt_ids: all_receipt_ids,
        payments,
    })
}

fn validate_view(view: &DividendUiProjectionInputV1) -> Result<(), DividendUiProjectionErrorV1> {
    let mut action_ids = BTreeSet::new();
    for action in &view.actions {
        if action.action_id.trim().is_empty() || !action_ids.insert(action.action_id.as_str()) {
            return Err(DividendUiProjectionErrorV1::InvalidIdentity);
        }
        if action.pay_day < 0 {
            return Err(DividendUiProjectionErrorV1::InvalidDay);
        }
        if !matches!(
            action.status.as_str(),
            "ANNOUNCED" | "RECORDED" | "PAYABLE" | "PAID" | "CANCELLED"
        ) {
            return Err(DividendUiProjectionErrorV1::InvalidStatus);
        }
    }
    let mut claim_ids = BTreeSet::new();
    for claim in &view.claims {
        if claim.claim_id.trim().is_empty() || !claim_ids.insert(claim.claim_id.as_str()) {
            return Err(DividendUiProjectionErrorV1::InvalidIdentity);
        }
    }
    let mut receipt_ids = BTreeSet::new();
    for receipt in &view.receipts {
        if receipt.claim_id.trim().is_empty() || !receipt_ids.insert(receipt.claim_id.as_str()) {
            return Err(DividendUiProjectionErrorV1::InvalidIdentity);
        }
        if !matches!(
            receipt.status.as_str(),
            "FAILED" | "PARTIALLY_PAID" | "PAID"
        ) {
            return Err(DividendUiProjectionErrorV1::InvalidStatus);
        }
    }
    Ok(())
}

fn selected_first<'a>(
    actions: &'a [DividendUiActionInputV1],
    selected_action_id: Option<&str>,
) -> Vec<&'a DividendUiActionInputV1> {
    let mut result = Vec::with_capacity(actions.len());
    if let Some(selected) = selected_action_id {
        if let Some(action) = actions.iter().find(|action| action.action_id == selected) {
            result.push(action);
        }
    }
    for action in actions {
        if !result
            .iter()
            .any(|existing| existing.action_id == action.action_id)
        {
            result.push(action);
        }
    }
    result
}

fn next_pay_day(actions: &[DividendUiActionInputV1]) -> i64 {
    let mut next = -1;
    for action in actions {
        if action.status != "CANCELLED" && (next < 0 || action.pay_day < next) {
            next = action.pay_day;
        }
    }
    next
}

fn payment_reason(
    item: &DividendUiPaymentItemInputV1,
    receipt: Option<&DividendUiReceiptInputV1>,
    action: Option<&DividendUiActionInputV1>,
) -> &'static str {
    if let Some(receipt) = receipt {
        return match receipt.status.as_str() {
            "FAILED" => "PAYMENT_FAILED",
            "PARTIALLY_PAID" => "PARTIAL_PAYMENT_REMAINS",
            "PAID" => "ALREADY_PAID",
            _ => "NO_CURRENT_QUOTE",
        };
    }
    if action.is_none_or(|action| !action.quote_available) {
        return "NO_CURRENT_QUOTE";
    }
    if item.remaining_amount_minor_units <= 0 {
        return "NOTHING_REMAINING";
    }
    "READY_TO_PAY"
}

fn empty(state: DividendUiStateV1) -> DividendUiProjectionV1 {
    DividendUiProjectionV1 {
        state,
        action_ids: Vec::new(),
        claim_ids: Vec::new(),
        receipt_ids: Vec::new(),
        payments: Vec::new(),
    }
}

#[cfg(test)]
mod tests {
    use super::{
        project_dividend_ui, DividendUiActionInputV1, DividendUiClaimInputV1,
        DividendUiPaymentItemInputV1, DividendUiProjectionInputV1, DividendUiReceiptInputV1,
        DividendUiStateV1,
    };

    fn action(id: &str, status: &str, pay_day: i64, quoted: bool) -> DividendUiActionInputV1 {
        DividendUiActionInputV1 {
            action_id: id.to_owned(),
            pay_day,
            status: status.to_owned(),
            quote_available: quoted,
        }
    }

    fn claim(id: &str) -> DividendUiClaimInputV1 {
        DividendUiClaimInputV1 {
            claim_id: id.to_owned(),
        }
    }

    #[test]
    fn reports_explicit_empty_states_without_fabricating_rows() {
        assert_eq!(
            project_dividend_ui(None, None).expect("empty").state,
            DividendUiStateV1::NoRuntime
        );
        let no_announcements = DividendUiProjectionInputV1 {
            service_day: 1,
            actions: Vec::new(),
            claims: Vec::new(),
            receipts: Vec::new(),
            payment_items: Vec::new(),
        };
        assert_eq!(
            project_dividend_ui(Some(&no_announcements), None)
                .expect("empty")
                .state,
            DividendUiStateV1::NoAnnouncements
        );
        let no_quotes = DividendUiProjectionInputV1 {
            service_day: 1,
            actions: vec![action("a", "PAYABLE", 5, false)],
            claims: vec![claim("c")],
            receipts: Vec::new(),
            payment_items: Vec::new(),
        };
        assert_eq!(
            project_dividend_ui(Some(&no_quotes), None)
                .expect("no quotes")
                .state,
            DividendUiStateV1::NoQuotes
        );
    }

    #[test]
    fn prioritizes_selected_action_and_reports_not_pay_day() {
        let view = DividendUiProjectionInputV1 {
            service_day: 2,
            actions: vec![
                action("a", "PAYABLE", 5, true),
                action("b", "CANCELLED", 4, true),
                action("c", "PAYABLE", 3, true),
            ],
            claims: vec![claim("claim-a")],
            receipts: Vec::new(),
            payment_items: Vec::new(),
        };
        let projected = project_dividend_ui(Some(&view), Some("b")).expect("projection");
        assert_eq!(projected.state, DividendUiStateV1::NotPayDay);
        assert_eq!(projected.action_ids, vec!["b", "a", "c"]);
    }

    #[test]
    fn computes_payment_readiness_and_stable_reasons() {
        let view = DividendUiProjectionInputV1 {
            service_day: 5,
            actions: vec![
                action("a", "PAYABLE", 5, true),
                action("b", "PAYABLE", 5, false),
            ],
            claims: vec![claim("claim-a"), claim("claim-b")],
            receipts: vec![DividendUiReceiptInputV1 {
                claim_id: "claim-a".to_owned(),
                status: "PARTIALLY_PAID".to_owned(),
            }],
            payment_items: vec![
                DividendUiPaymentItemInputV1 {
                    claim_id: "claim-a".to_owned(),
                    action_id: "a".to_owned(),
                    remaining_amount_minor_units: 5,
                },
                DividendUiPaymentItemInputV1 {
                    claim_id: "claim-b".to_owned(),
                    action_id: "b".to_owned(),
                    remaining_amount_minor_units: 5,
                },
            ],
        };
        let projected = project_dividend_ui(Some(&view), None).expect("projection");
        assert_eq!(projected.state, DividendUiStateV1::Ready);
        assert_eq!(projected.payments[0].reason_code, "PARTIAL_PAYMENT_REMAINS");
        assert!(projected.payments[0].can_pay);
        assert_eq!(projected.payments[1].reason_code, "NO_CURRENT_QUOTE");
        assert!(!projected.payments[1].can_pay);
    }
}
