//! 可见-ASCII 订单文本且有符号-范围校验。

use crate::error::error;
use crate::{OrderError, OrderErrorCode};
use std::collections::BTreeMap;

pub(crate) fn require_identifier(
    value: String,
    label: &'static str,
    maximum_length: usize,
) -> Result<String, OrderError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(error(
            OrderErrorCode::InvalidIdentifier,
            &format!(
                "{label} must be visible ASCII without spaces and at most {maximum_length} bytes"
            ),
        ));
    }
    Ok(value)
}

pub(crate) fn optional_identifier(
    value: Option<String>,
    label: &'static str,
    maximum_length: usize,
) -> Result<Option<String>, OrderError> {
    value
        .map(|current| require_identifier(current, label, maximum_length))
        .transpose()
}

pub(crate) fn require_sha256(value: String, label: &'static str) -> Result<String, OrderError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(error(
            OrderErrorCode::InvalidHash,
            &format!("{label} must be lower-case SHA-256"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_non_negative_i64(value: u64, label: &'static str) -> Result<u64, OrderError> {
    if value > i64::MAX as u64 {
        return Err(error(
            OrderErrorCode::Overflow,
            &format!("{label} exceeds signed 64-bit range"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_positive_i64(value: u64, label: &'static str) -> Result<u64, OrderError> {
    if value == 0 || value > i64::MAX as u64 {
        return Err(error(
            OrderErrorCode::Overflow,
            &format!("{label} must be positive and fit signed 64-bit range"),
        ));
    }
    Ok(value)
}

pub(crate) fn map_stock_instrument_id(
    legacy: &str,
    mappings: &BTreeMap<String, String>,
) -> Result<String, OrderError> {
    if !legacy.starts_with("equity:") && !legacy.starts_with("eq.") {
        return Ok(legacy.to_owned());
    }
    mappings.get(legacy).cloned().ok_or_else(|| {
        error(
            OrderErrorCode::InvalidIdentifier,
            "missing company catalog migration mapping for instrumentId",
        )
    })
}
