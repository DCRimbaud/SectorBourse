//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-orders/src/observation.rs
//! Crate：sxb-orders
//!
//! 职责：
//!   定义可持久化观察键，用转义分隔符绑定账户、订单和尝试身份。
//!
//! 边界与不变量：
//!   纯值 codec，不访问游戏、UI、文件、JNI 或可变状态；旧 NUL 分隔值失败关闭。
//!
//! 已知风险：
//!   前缀、百分号转义和段长度限制必须符合冻结重放栅栏。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::error::error;
use crate::text::require_identifier;
use crate::{OrderError, OrderErrorCode};

const PREFIX: &str = "obs1";
const DELIMITER: char = '|';

/// 已解码的可见 ASCII 观察身份。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ObservationKeyV1 {
    encoded: String,
    account_id: String,
    order_id: String,
    attempt_id: String,
}

impl ObservationKeyV1 {
    /// 把一个观察身份编码为持久化键格式。
    pub fn encode(
        account_id: String,
        order_id: String,
        attempt_id: String,
    ) -> Result<String, OrderError> {
        let account = require_identifier(account_id, "accountId", 64)?;
        let order = require_identifier(order_id, "orderId", 128)?;
        let attempt = require_identifier(attempt_id, "attemptId", 128)?;
        Ok(format!(
            "{PREFIX}{DELIMITER}{}{DELIMITER}{}{DELIMITER}{}",
            escape(&account),
            escape(&order),
            escape(&attempt)
        ))
    }

    /// 解析一个持久化观察键。
    pub fn parse(value: &str) -> Result<Self, OrderError> {
        let mut parts = value.split(DELIMITER);
        if parts.next() != Some(PREFIX) {
            return Err(invalid("observation key prefix is invalid"));
        }
        let account_id = decode(parts.next(), "accountId", 64)?;
        let order_id = decode(parts.next(), "orderId", 128)?;
        let attempt_id = decode(parts.next(), "attemptId", 128)?;
        if parts.next().is_some() {
            return Err(invalid("observation key has too many segments"));
        }
        Ok(Self {
            encoded: value.to_owned(),
            account_id,
            order_id,
            attempt_id,
        })
    }

    /// 返回精确编码键。
    #[must_use]
    pub fn encoded(&self) -> &str {
        &self.encoded
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回观察尝试身份。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }
}

fn escape(value: &str) -> String {
    let mut result = String::with_capacity(value.len());
    for character in value.chars() {
        match character {
            '%' => result.push_str("%25"),
            DELIMITER => result.push_str("%7C"),
            _ => result.push(character),
        }
    }
    result
}

fn decode(
    value: Option<&str>,
    label: &'static str,
    maximum_length: usize,
) -> Result<String, OrderError> {
    let source = value.ok_or_else(|| invalid("observation key has too few segments"))?;
    let mut decoded = String::with_capacity(source.len());
    let mut remaining = source.as_bytes();
    while let Some((first, rest)) = remaining.split_first() {
        if *first != b'%' {
            decoded.push(char::from(*first));
            remaining = rest;
            continue;
        }
        if let Some(after) = rest.strip_prefix(b"25") {
            decoded.push('%');
            remaining = after;
        } else if let Some(after) = rest.strip_prefix(b"7C") {
            decoded.push(DELIMITER);
            remaining = after;
        } else {
            return Err(invalid("observation key has invalid escape"));
        }
    }
    require_identifier(decoded, label, maximum_length)
}

fn invalid(message: &str) -> OrderError {
    error(OrderErrorCode::InvalidIdentifier, message)
}

#[cfg(test)]
mod tests {
    use super::ObservationKeyV1;

    #[test]
    fn round_trips_escaped_visible_ascii_segments() -> Result<(), Box<dyn std::error::Error>> {
        let encoded = ObservationKeyV1::encode(
            "acct%|1".to_owned(),
            "ord%|2".to_owned(),
            "attempt%|3".to_owned(),
        )?;
        assert_eq!("obs1|acct%25%7C1|ord%25%7C2|attempt%25%7C3", encoded);
        let parsed = ObservationKeyV1::parse(&encoded)?;
        assert_eq!(encoded, parsed.encoded());
        assert_eq!("acct%|1", parsed.account_id());
        assert_eq!("ord%|2", parsed.order_id());
        assert_eq!("attempt%|3", parsed.attempt_id());
        Ok(())
    }

    #[test]
    fn rejects_legacy_and_malformed_keys() {
        assert!(ObservationKeyV1::parse("acct\0order\0attempt").is_err());
        assert!(ObservationKeyV1::parse("obs1|acct|order").is_err());
        assert!(ObservationKeyV1::parse("obs1|acct|order|attempt|extra").is_err());
        assert!(ObservationKeyV1::parse("obs1|acct%2F|order|attempt").is_err());
    }
}
