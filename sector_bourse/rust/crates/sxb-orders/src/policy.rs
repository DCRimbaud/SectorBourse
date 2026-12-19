//! 确定性订单预占策略且 策略哈希。

use crate::error::error;
use crate::text::require_identifier;
use crate::{OrderError, OrderErrorCode};
use sha2::{Digest, Sha256};
use sxb_math::mul_div_ceiling;
use sxb_types::{Money, RateBps, RATE_BPS_RATIO_DENOMINATOR};

/// 不可变保守现金-预占策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderReservationPolicyV1 {
    policy_id: String,
    price_buffer_bps: RateBps,
    impact_buffer_bps: RateBps,
    fee_rate_bps: RateBps,
    minimum_fee: Money,
    policy_hash: String,
}

impl OrderReservationPolicyV1 {
    /// 创建一个已校验策略并计算规范哈希。
    pub fn new(
        policy_id: String,
        price_buffer_bps: RateBps,
        impact_buffer_bps: RateBps,
        fee_rate_bps: RateBps,
        minimum_fee: Money,
    ) -> Result<Self, OrderError> {
        let policy_id = require_identifier(policy_id, "policyId", 128)?;
        if price_buffer_bps.minor_units() < 0
            || impact_buffer_bps.minor_units() < 0
            || fee_rate_bps.minor_units() < 0
            || minimum_fee.is_negative()
        {
            return Err(error(
                OrderErrorCode::NegativeValue,
                "policy rates and minimum fee must be non-negative",
            ));
        }
        let policy_hash = compute_policy_hash(
            &policy_id,
            price_buffer_bps,
            impact_buffer_bps,
            fee_rate_bps,
            minimum_fee,
        );
        Ok(Self {
            policy_id,
            price_buffer_bps,
            impact_buffer_bps,
            fee_rate_bps,
            minimum_fee,
            policy_hash,
        })
    }

    /// 返回策略身份。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回价格缓冲区。
    #[must_use]
    pub const fn price_buffer_bps(&self) -> RateBps {
        self.price_buffer_bps
    }

    /// 返回冲击缓冲区。
    #[must_use]
    pub const fn impact_buffer_bps(&self) -> RateBps {
        self.impact_buffer_bps
    }

    /// 返回 proportional 费用利率。
    #[must_use]
    pub const fn fee_rate_bps(&self) -> RateBps {
        self.fee_rate_bps
    }

    /// 返回 minimum 费用。
    #[must_use]
    pub const fn minimum_fee(&self) -> Money {
        self.minimum_fee
    }

    /// 返回策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 计算 trusted 实际费用用于一个非负名义金额。
    pub fn fee_for(&self, notional: Money) -> Result<Money, OrderError> {
        if notional.is_negative() {
            return Err(error(
                OrderErrorCode::NegativeValue,
                "notional must be non-negative",
            ));
        }
        let proportional = Money::from_minor_units(
            mul_div_ceiling(
                notional.minor_units(),
                self.fee_rate_bps.minor_units(),
                RATE_BPS_RATIO_DENOMINATOR,
            )
            .map_err(|_| error(OrderErrorCode::Overflow, "fee calculation overflowed"))?,
        );
        Ok(if proportional < self.minimum_fee {
            self.minimum_fee
        } else {
            proportional
        })
    }
}

fn compute_policy_hash(
    policy_id: &str,
    price_buffer_bps: RateBps,
    impact_buffer_bps: RateBps,
    fee_rate_bps: RateBps,
    minimum_fee: Money,
) -> String {
    let mut digest = Sha256::new();
    update(&mut digest, policy_id);
    update(&mut digest, &price_buffer_bps.minor_units().to_string());
    update(&mut digest, &impact_buffer_bps.minor_units().to_string());
    update(&mut digest, &fee_rate_bps.minor_units().to_string());
    update(&mut digest, &minimum_fee.minor_units().to_string());
    let bytes = digest.finalize();
    let mut output = String::with_capacity(64);
    for byte in bytes {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    output
}

fn update(digest: &mut Sha256, value: &str) {
    let bytes = value.as_bytes();
    digest.update(u32::try_from(bytes.len()).unwrap_or(u32::MAX).to_be_bytes());
    digest.update(bytes);
}

#[cfg(test)]
mod tests {
    use super::OrderReservationPolicyV1;
    use sxb_types::{Money, RateBps};

    #[test]
    fn default_policy_hash_matches_java_probe() -> Result<(), Box<dyn std::error::Error>> {
        let policy = OrderReservationPolicyV1::new(
            "cash-reservation-v1".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            Money::zero(),
        )?;
        assert_eq!(
            policy.policy_hash(),
            "30150d14607824e858dad7e091bd782cd3b5b26cfd798656b32c7277e10578d1"
        );
        Ok(())
    }

    #[test]
    fn fee_uses_ceiling_and_minimum() -> Result<(), Box<dyn std::error::Error>> {
        let policy = OrderReservationPolicyV1::new(
            "fee-policy".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(1_000_000)?,
            Money::from_minor_units(5),
        )?;
        assert_eq!(
            policy.fee_for(Money::from_minor_units(101))?,
            Money::from_minor_units(5)
        );
        assert_eq!(
            policy.fee_for(Money::from_minor_units(10_000))?,
            Money::from_minor_units(100)
        );
        Ok(())
    }
}
