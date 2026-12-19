//! 被显式校验器接受的独立 `sector_bourse.save_attempt` sidecar 文本。
//!
//! 构造必须经过调用方提供的校验器；值保留精确源文本用于哈希和回读，不在传输层解码或改写。
//! sidecar 键固定且根不直接引用它，生命周期与 CAS 由保存尝试协议单独管理。
//!
//! 本模块只做传输值，不写物理 sidecar、不执行状态迁移或稳定回读。生产适配器必须接入冻结的
//! 冻结校验器，不能提供放行无效数据的宽松回调。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::save_attempt_recovery::{
    decode_save_attempt_recovery, encode_save_attempt_recovery, SaveAttemptRecoveryRecordV1,
};
use super::{error, StateStoreError, StateStoreErrorCode};

/// 固定独立保存尝试 sidecar 键。
pub const SAVE_ATTEMPT_SIDECAR_KEY: &str = "sector_bourse.save_attempt";

/// 已经由显式校验器接受的精确保存尝试 sidecar 文本。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicationSaveAttemptSidecarV1 {
    text: String,
}

impl PublicationSaveAttemptSidecarV1 {
    /// 编码并严格校验一个强类型恢复记录。
    ///
    /// # 错误
    ///
    /// 内部编码无法通过严格 sidecar 编解码器往返时，返回字段或哈希错误。
    pub fn from_record(record: &SaveAttemptRecoveryRecordV1) -> Result<Self, StateStoreError> {
        let text = encode_save_attempt_recovery(record);
        decode_save_attempt_recovery(&text)?;
        Ok(Self { text })
    }

    /// 在调用方提供的校验器接受精确文本后创建 sidecar。
    ///
    /// # 错误
    ///
    /// 校验器拒绝源文本或返回空白诊断时，返回字段错误。
    pub fn new<F>(text: String, validator: F) -> Result<Self, StateStoreError>
    where
        F: FnOnce(&str) -> Result<(), String>,
    {
        match validator(&text) {
            Ok(()) => Ok(Self { text }),
            Err(diagnostic) if diagnostic.trim().is_empty() => Err(error(
                StateStoreErrorCode::InvalidField,
                "save-attempt sidecar validator rejected with a blank diagnostic",
            )),
            Err(diagnostic) => Err(error(
                StateStoreErrorCode::InvalidField,
                format!("save-attempt sidecar rejected: {diagnostic}"),
            )),
        }
    }

    /// 返回精确已校验持久化文本。
    #[must_use]
    pub fn text(&self) -> &str {
        &self.text
    }

    /// 返回 sole 规范物理键。
    #[must_use]
    pub const fn key(&self) -> &'static str {
        SAVE_ATTEMPT_SIDECAR_KEY
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RECORD_JSON: &str = include_str!("../../../fixtures/save/save-attempt-recovery-v1.json");

    #[test]
    fn accepts_only_text_approved_by_validator() -> Result<(), Box<dyn std::error::Error>> {
        let sidecar =
            PublicationSaveAttemptSidecarV1::new("{\"schema_version\":1}".to_owned(), |value| {
                if value.contains("\"schema_version\":1") {
                    Ok(())
                } else {
                    Err("schema mismatch".to_owned())
                }
            })?;
        assert_eq!(sidecar.key(), SAVE_ATTEMPT_SIDECAR_KEY);
        assert_eq!(sidecar.text(), "{\"schema_version\":1}");
        Ok(())
    }

    #[test]
    fn rejects_validator_failure() {
        let result = PublicationSaveAttemptSidecarV1::new("invalid".to_owned(), |_| {
            Err("schema mismatch".to_owned())
        });
        assert!(result.is_err());
    }

    #[test]
    fn typed_codec_round_trip_builds_sidecar() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_save_attempt_recovery(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let sidecar = PublicationSaveAttemptSidecarV1::from_record(&record)?;
        assert_eq!(sidecar.text(), RECORD_JSON.trim_end_matches(['\r', '\n']));
        Ok(())
    }
}
