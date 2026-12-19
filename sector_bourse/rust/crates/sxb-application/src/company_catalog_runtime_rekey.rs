//! 公司目录主键迁移所需的 Rust 运行时显式映射。
//!
//! 映射由同代运行时迁移候选签发，覆盖股票工具、公司身份及无法仅由 Rust live 快照
//! 重算的跨 owner 引用哈希。缺失映射、空标识或链式冲突一律 fail closed。

use crate::{LiveRuntimeError, LiveRuntimeErrorCode};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Rust live HISTORY 和可选子载体的公司目录迁移映射集。
#[derive(Clone, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct CompanyCatalogRustRekeyV1 {
    /// 旧股票工具主键到目标主键的完整映射；未改号股票也包含恒等条目。
    pub instrument_ids: BTreeMap<String, String>,
    /// 旧公司主键到目标公司主键的完整映射；未改号公司也包含恒等条目。
    pub company_ids: BTreeMap<String, String>,
    /// 旧 impact-state 哈希到目标哈希的完整映射。
    pub impact_state_hashes: BTreeMap<String, String>,
    /// 旧 participant-open-input 哈希到目标哈希的完整映射。
    pub participant_open_input_hashes: BTreeMap<String, String>,
    /// 旧持仓载荷哈希到目标哈希的完整映射。
    pub position_payload_hashes: BTreeMap<String, String>,
    /// 旧终止计划身份到目标身份的完整映射。
    pub termination_plan_ids: BTreeMap<String, String>,
    /// 旧终止流动性报价身份到目标身份的完整映射。
    pub termination_quote_ids: BTreeMap<String, String>,
    /// 旧终止流动性报价哈希到目标哈希的完整映射。
    pub termination_quote_hashes: BTreeMap<String, String>,
    /// 旧终止公司状态哈希到目标哈希的完整映射。
    pub termination_company_state_hashes: BTreeMap<String, String>,
    /// 旧终止市场证据哈希到目标哈希的完整映射。
    pub termination_market_evidence_hashes: BTreeMap<String, String>,
    /// 旧终止批次身份哈希到目标哈希的完整映射。
    pub termination_batch_identity_hashes: BTreeMap<String, String>,
}

impl CompanyCatalogRustRekeyV1 {
    /// 校验全部映射为可见 ASCII 标识或小写 SHA-256，并拒绝非恒等链式目标。
    pub fn validate(&self) -> Result<(), LiveRuntimeError> {
        validate_identifier_map(&self.instrument_ids, "instrument_ids")?;
        validate_identifier_map(&self.company_ids, "company_ids")?;
        validate_hash_map(&self.impact_state_hashes, "impact_state_hashes")?;
        validate_hash_map(
            &self.participant_open_input_hashes,
            "participant_open_input_hashes",
        )?;
        validate_hash_map(&self.position_payload_hashes, "position_payload_hashes")?;
        validate_identifier_map(&self.termination_plan_ids, "termination_plan_ids")?;
        validate_identifier_map(&self.termination_quote_ids, "termination_quote_ids")?;
        validate_hash_map(&self.termination_quote_hashes, "termination_quote_hashes")?;
        validate_hash_map(
            &self.termination_company_state_hashes,
            "termination_company_state_hashes",
        )?;
        validate_hash_map(
            &self.termination_market_evidence_hashes,
            "termination_market_evidence_hashes",
        )?;
        validate_hash_map(
            &self.termination_batch_identity_hashes,
            "termination_batch_identity_hashes",
        )?;
        Ok(())
    }

    pub(crate) fn instrument_id(&self, legacy: &str) -> Result<String, LiveRuntimeError> {
        require_mapping(&self.instrument_ids, legacy, "instrumentId")
    }

    pub(crate) fn rekey_instrument_id(&self, legacy: &str) -> Result<String, LiveRuntimeError> {
        if legacy.starts_with("equity:") || legacy.starts_with("eq.") {
            self.instrument_id(legacy)
        } else {
            Ok(legacy.to_owned())
        }
    }

    pub(crate) fn company_id(&self, legacy: &str) -> Result<String, LiveRuntimeError> {
        require_mapping(&self.company_ids, legacy, "companyId")
    }

    pub(crate) fn position_payload_hash(&self, legacy: &str) -> Result<String, LiveRuntimeError> {
        // 既有迁移在旧持仓前像已经不可恢复时保留历史来源证据；Rust 终止回执必须
        // 采用同一规则，不能因为缺少旧版本持仓载荷映射而拒绝合法历史。
        Ok(self
            .position_payload_hashes
            .get(legacy)
            .cloned()
            .unwrap_or_else(|| legacy.to_owned()))
    }

    pub(crate) fn termination_plan_id(&self, legacy: &str) -> Result<String, LiveRuntimeError> {
        require_mapping(&self.termination_plan_ids, legacy, "terminationPlanId")
    }

    pub(crate) fn termination_quote_id(&self, legacy: &str) -> Result<String, LiveRuntimeError> {
        require_mapping(&self.termination_quote_ids, legacy, "terminationQuoteId")
    }

    pub(crate) fn termination_quote_hash(&self, legacy: &str) -> Result<String, LiveRuntimeError> {
        require_mapping(
            &self.termination_quote_hashes,
            legacy,
            "terminationQuoteHash",
        )
    }

    pub(crate) fn termination_company_state_hash(
        &self,
        legacy: &str,
    ) -> Result<String, LiveRuntimeError> {
        require_mapping(
            &self.termination_company_state_hashes,
            legacy,
            "terminationCompanyStateHash",
        )
    }

    pub(crate) fn termination_market_evidence_hash(
        &self,
        legacy: &str,
    ) -> Result<String, LiveRuntimeError> {
        require_mapping(
            &self.termination_market_evidence_hashes,
            legacy,
            "terminationMarketEvidenceHash",
        )
    }

    pub(crate) fn termination_batch_identity_hash(
        &self,
        legacy: &str,
    ) -> Result<String, LiveRuntimeError> {
        require_mapping(
            &self.termination_batch_identity_hashes,
            legacy,
            "terminationBatchIdentityHash",
        )
    }
}

fn validate_identifier_map(
    values: &BTreeMap<String, String>,
    field: &'static str,
) -> Result<(), LiveRuntimeError> {
    let mut targets = BTreeMap::new();
    for (legacy, target) in values {
        require_visible_identifier(legacy, field)?;
        require_visible_identifier(target, field)?;
        if targets.insert(target.as_str(), legacy.as_str()).is_some() {
            return Err(invalid(format!(
                "{field} contains duplicate migration targets"
            )));
        }
        if let Some(next) = values.get(target) {
            if next != target {
                return Err(invalid(format!(
                    "{field} contains a chained migration mapping"
                )));
            }
        }
    }
    Ok(())
}

fn validate_hash_map(
    values: &BTreeMap<String, String>,
    field: &'static str,
) -> Result<(), LiveRuntimeError> {
    let mut targets = BTreeMap::new();
    for (legacy, target) in values {
        require_sha256(legacy, field)?;
        require_sha256(target, field)?;
        if targets.insert(target.as_str(), legacy.as_str()).is_some() {
            return Err(invalid(format!(
                "{field} contains duplicate migration targets"
            )));
        }
        if let Some(next) = values.get(target) {
            if next != target {
                return Err(invalid(format!(
                    "{field} contains a chained migration mapping"
                )));
            }
        }
    }
    Ok(())
}

fn require_mapping(
    values: &BTreeMap<String, String>,
    legacy: &str,
    field: &'static str,
) -> Result<String, LiveRuntimeError> {
    values
        .get(legacy)
        .cloned()
        .ok_or_else(|| invalid(format!("missing company catalog mapping for {field}")))
}

fn require_visible_identifier(value: &str, field: &'static str) -> Result<(), LiveRuntimeError> {
    if value.is_empty()
        || value.len() > 128
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(invalid(format!("{field} contains an invalid identifier")));
    }
    Ok(())
}

fn require_sha256(value: &str, field: &'static str) -> Result<(), LiveRuntimeError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(invalid(format!("{field} contains an invalid SHA-256")));
    }
    Ok(())
}

fn invalid(diagnostic: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(LiveRuntimeErrorCode::InvalidConfig, diagnostic.into())
}

#[cfg(test)]
mod tests {
    use super::CompanyCatalogRustRekeyV1;
    use crate::LiveRuntimeErrorCode;

    #[test]
    fn serde_contract_is_strict_camel_case_and_rejects_chains(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mapping = CompanyCatalogRustRekeyV1 {
            instrument_ids: std::collections::BTreeMap::from([(
                "equity:legacy".to_owned(),
                "eq.target".to_owned(),
            )]),
            company_ids: std::collections::BTreeMap::from([(
                "company.legacy".to_owned(),
                "company.target".to_owned(),
            )]),
            impact_state_hashes: std::collections::BTreeMap::from([(
                "a".repeat(64),
                "b".repeat(64),
            )]),
            participant_open_input_hashes: std::collections::BTreeMap::from([(
                "c".repeat(64),
                "d".repeat(64),
            )]),
            position_payload_hashes: std::collections::BTreeMap::from([(
                "e".repeat(64),
                "f".repeat(64),
            )]),
            termination_plan_ids: std::collections::BTreeMap::from([(
                "plan.legacy".to_owned(),
                "plan.target".to_owned(),
            )]),
            termination_quote_ids: std::collections::BTreeMap::from([(
                "quote.legacy".to_owned(),
                "quote.target".to_owned(),
            )]),
            termination_quote_hashes: std::collections::BTreeMap::from([(
                "1".repeat(64),
                "2".repeat(64),
            )]),
            termination_company_state_hashes: std::collections::BTreeMap::from([(
                "3".repeat(64),
                "4".repeat(64),
            )]),
            termination_market_evidence_hashes: std::collections::BTreeMap::from([(
                "5".repeat(64),
                "6".repeat(64),
            )]),
            termination_batch_identity_hashes: std::collections::BTreeMap::from([(
                "7".repeat(64),
                "8".repeat(64),
            )]),
        };
        mapping.validate()?;
        let encoded = serde_json::to_string(&mapping)?;
        assert!(encoded.contains("\"instrumentIds\""));
        assert!(encoded.contains("\"terminationBatchIdentityHashes\""));
        assert_eq!(
            serde_json::from_str::<CompanyCatalogRustRekeyV1>(&encoded)?,
            mapping
        );
        assert!(
            serde_json::from_str::<CompanyCatalogRustRekeyV1>(&encoded.replacen(
                '{',
                "{\"unexpected\":{},",
                1
            ))
            .is_err()
        );

        let mut chained = mapping.clone();
        chained
            .instrument_ids
            .insert("eq.target".to_owned(), "eq.final".to_owned());
        assert_eq!(
            chained.validate().err().map(|error| error.code()),
            Some(LiveRuntimeErrorCode::InvalidConfig)
        );
        let mut chained_hash = mapping.clone();
        chained_hash
            .impact_state_hashes
            .insert("b".repeat(64), "9".repeat(64));
        assert_eq!(
            chained_hash.validate().err().map(|error| error.code()),
            Some(LiveRuntimeErrorCode::InvalidConfig)
        );

        let mut duplicate_identifier_target = mapping.clone();
        duplicate_identifier_target
            .instrument_ids
            .insert("equity:other".to_owned(), "eq.target".to_owned());
        duplicate_identifier_target
            .instrument_ids
            .insert("eq.target".to_owned(), "eq.target".to_owned());
        assert_eq!(
            duplicate_identifier_target
                .validate()
                .err()
                .map(|error| error.code()),
            Some(LiveRuntimeErrorCode::InvalidConfig)
        );

        let mut duplicate_hash_target = mapping;
        duplicate_hash_target
            .impact_state_hashes
            .insert("9".repeat(64), "b".repeat(64));
        duplicate_hash_target
            .impact_state_hashes
            .insert("b".repeat(64), "b".repeat(64));
        assert_eq!(
            duplicate_hash_target
                .validate()
                .err()
                .map(|error| error.code()),
            Some(LiveRuntimeErrorCode::InvalidConfig)
        );
        Ok(())
    }
}
