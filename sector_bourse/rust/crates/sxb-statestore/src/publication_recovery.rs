//! 根引用的精确可选恢复载荷及其哈希证据。
//!
//! 恢复文本必须是对象，并声明受支持的 `recovery_schema_version`。构造保留包含空白在内的原始
//! 字节并计算精确 UTF-8 SHA-256；根引用据此阻止载荷被静默替换。
//!
//! 本模块只保存值和哈希，不写 `sector_bourse.recovery`，不解码完整恢复业务 schema，也不执行
//! Save 恢复或权威切换。完整业务校验在 schema 迁移前仍由外层适配器负责。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::manifest::hash_text;
use super::{error, StateStoreError, StateStoreErrorCode};
use serde::Deserialize;
use serde_json::Value;

/// 精确恢复文本且 其根-引用证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicationRecoveryV1 {
    text: String,
    schema_version: u32,
    sha256_utf8: String,
}

impl PublicationRecoveryV1 {
    /// 解析一个恢复载荷且 派生其 精确哈希。
    ///
    /// # 错误
    ///
    /// 当载荷不是对象或未声明受支持的 schema 版本时，返回字段错误。
    pub fn new(text: String) -> Result<Self, StateStoreError> {
        let value: Value = serde_json::from_str(&text).map_err(|failure| {
            error(
                StateStoreErrorCode::InvalidJson,
                format!("recovery JSON decoding failed: {failure}"),
            )
        })?;
        if !value.is_object() {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "recovery payload must be a JSON object",
            ));
        }
        let header: RecoveryHeader = serde_json::from_str(&text).map_err(|failure| {
            error(
                StateStoreErrorCode::InvalidField,
                format!("recovery_schema_version must be an unambiguous integer: {failure}"),
            )
        })?;
        let schema_version = header.recovery_schema_version;
        if schema_version != 1 {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "recovery_schema_version must be one",
            ));
        }
        let sha256_utf8 = hash_text(&text);
        Ok(Self {
            text,
            schema_version,
            sha256_utf8,
        })
    }

    /// 返回精确恢复来源文本。
    #[must_use]
    pub fn text(&self) -> &str {
        &self.text
    }

    /// 返回必需 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回 prefixed SHA-256 的精确 UTF-8 字节。
    #[must_use]
    pub fn sha256_utf8(&self) -> &str {
        &self.sha256_utf8
    }
}

#[derive(Deserialize)]
struct RecoveryHeader {
    recovery_schema_version: u32,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserves_exact_text_and_derives_hash() -> Result<(), Box<dyn std::error::Error>> {
        let text = "{\"recovery_schema_version\":1,\"payload\":\"a b\"}".to_owned();
        let recovery = PublicationRecoveryV1::new(text.clone())?;
        assert_eq!(recovery.text(), text);
        assert_eq!(recovery.schema_version(), 1);
        assert_eq!(recovery.sha256_utf8(), hash_text(&text));
        Ok(())
    }

    #[test]
    fn rejects_non_object_and_wrong_schema() {
        assert!(PublicationRecoveryV1::new("[1]".to_owned()).is_err());
        assert!(PublicationRecoveryV1::new("{\"recovery_schema_version\":2}".to_owned()).is_err());
    }
}
