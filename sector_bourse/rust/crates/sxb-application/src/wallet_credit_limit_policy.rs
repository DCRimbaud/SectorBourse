//! 钱包信用额度策略与余额准入判定。
//!
//! 职责：在 Rust 内决定原始 32 位信用上限或扩展 64 位定点上限，并判定一个余额是否可进入
//! 玩家钱包宿主副作用边界。
//! 边界：纯值计算，不读取游戏钱包、设置文件、句柄、存档或 JNI。

use sxb_types::{Money, MAX_WHOLE_CREDITS, MONEY_SCALE};

/// 当前钱包信用额度策略版本。
pub const WALLET_CREDIT_LIMIT_POLICY_VERSION_V1: &str = "wallet-credit-limit-v1";

/// 原版有符号 32 位整信用点上限。
pub const ORIGINAL_MAX_WHOLE_CREDITS: i64 = i32::MAX as i64;

/// 原版策略允许的最大定点最小单位余额。
pub const ORIGINAL_MAX_BALANCE_MINOR_UNITS: i64 = ORIGINAL_MAX_WHOLE_CREDITS * MONEY_SCALE;

/// 扩展策略允许的最大定点最小单位余额。
pub const EXTENDED_MAX_BALANCE_MINOR_UNITS: i64 = MAX_WHOLE_CREDITS * MONEY_SCALE;

/// 已冻结的钱包信用额度策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct WalletCreditLimitPolicyV1 {
    extended: bool,
    maximum_balance_minor_units: i64,
}

impl WalletCreditLimitPolicyV1 {
    /// 返回是否启用扩展 64 位策略。
    #[must_use]
    pub const fn is_extended(self) -> bool {
        self.extended
    }

    /// 返回允许的最大余额，单位为最小货币单位。
    #[must_use]
    pub const fn maximum_balance_minor_units(self) -> i64 {
        self.maximum_balance_minor_units
    }

    /// 返回允许的最大余额值对象。
    #[must_use]
    pub const fn maximum_balance(self) -> Money {
        Money::from_minor_units(self.maximum_balance_minor_units)
    }
}

/// 按显式配置选择策略；缺失配置默认启用扩展上限。
#[must_use]
pub fn resolve_wallet_credit_limit_policy(
    configured_extended: Option<bool>,
) -> WalletCreditLimitPolicyV1 {
    if configured_extended.unwrap_or(true) {
        WalletCreditLimitPolicyV1 {
            extended: true,
            maximum_balance_minor_units: EXTENDED_MAX_BALANCE_MINOR_UNITS,
        }
    } else {
        WalletCreditLimitPolicyV1 {
            extended: false,
            maximum_balance_minor_units: ORIGINAL_MAX_BALANCE_MINOR_UNITS,
        }
    }
}

/// 判定余额是否非负、按整信用点对齐且不超过冻结策略上限。
#[must_use]
pub fn wallet_credit_limit_allows(
    policy: &WalletCreditLimitPolicyV1,
    balance_minor_units: i64,
) -> bool {
    balance_minor_units >= 0
        && balance_minor_units % MONEY_SCALE == 0
        && balance_minor_units <= policy.maximum_balance_minor_units
}

#[cfg(test)]
mod tests {
    use super::{
        resolve_wallet_credit_limit_policy, wallet_credit_limit_allows,
        EXTENDED_MAX_BALANCE_MINOR_UNITS, ORIGINAL_MAX_BALANCE_MINOR_UNITS,
        ORIGINAL_MAX_WHOLE_CREDITS,
    };
    use sxb_types::{Money, MONEY_SCALE};

    #[test]
    fn missing_and_true_default_to_extended_policy() {
        let missing = resolve_wallet_credit_limit_policy(None);
        let enabled = resolve_wallet_credit_limit_policy(Some(true));
        assert!(missing.is_extended());
        assert!(enabled.is_extended());
        assert_eq!(
            missing.maximum_balance_minor_units(),
            EXTENDED_MAX_BALANCE_MINOR_UNITS
        );
        assert_eq!(missing, enabled);
        assert_eq!(
            missing.maximum_balance(),
            Money::from_minor_units(EXTENDED_MAX_BALANCE_MINOR_UNITS)
        );
    }

    #[test]
    fn explicit_false_restores_original_signed_32_bit_limit() {
        let policy = resolve_wallet_credit_limit_policy(Some(false));
        assert!(!policy.is_extended());
        assert_eq!(
            policy.maximum_balance_minor_units(),
            ORIGINAL_MAX_BALANCE_MINOR_UNITS
        );
        assert!(wallet_credit_limit_allows(
            &policy,
            ORIGINAL_MAX_WHOLE_CREDITS * MONEY_SCALE
        ));
        assert!(!wallet_credit_limit_allows(
            &policy,
            (ORIGINAL_MAX_WHOLE_CREDITS + 1) * MONEY_SCALE
        ));
    }

    #[test]
    fn extended_policy_accepts_only_nonnegative_whole_credit_within_ledger_bound() {
        let policy = resolve_wallet_credit_limit_policy(Some(true));
        assert!(wallet_credit_limit_allows(&policy, 0));
        assert!(wallet_credit_limit_allows(
            &policy,
            (ORIGINAL_MAX_WHOLE_CREDITS + 1) * MONEY_SCALE
        ));
        assert!(wallet_credit_limit_allows(
            &policy,
            EXTENDED_MAX_BALANCE_MINOR_UNITS
        ));
        assert!(!wallet_credit_limit_allows(&policy, -MONEY_SCALE));
        assert!(!wallet_credit_limit_allows(&policy, 1));
        assert!(!wallet_credit_limit_allows(
            &policy,
            EXTENDED_MAX_BALANCE_MINOR_UNITS + 1
        ));
        assert!(!wallet_credit_limit_allows(&policy, i64::MAX));
    }
}
