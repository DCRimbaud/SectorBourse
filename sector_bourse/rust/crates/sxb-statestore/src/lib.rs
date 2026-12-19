//! StateStore generation、ACCOUNTS part、清单、根、根最后写入和保存尝试恢复的共享契约。
//!
//! 本 crate 统一规范键、哈希、六域描述符、严格 JSON codec、CAS 和错误类别，供应用组合根及
//! 宿主适配器复用。所有 generation 绑定值都必须由本 crate 的既有校验器证明身份和闭包。
//!
//! 本模块不持有游戏对象、文件、UI、JNI 或可变存档状态，也不直接写物理映射；part key 只是
//! 诊断和校验值。真实 Save 回调、进程生命周期和崩溃恢复仍由适配器负责。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

#![deny(missing_docs)]

use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_types::GenerationId;

mod accounts_part;
mod generation_part_set;
mod manifest;
mod placeholder;
mod publication_recovery;
mod publication_save_attempt;
mod root;
mod root_last_loader;
mod root_last_publisher;
mod root_publication_plan;
mod save_attempt_recovery;
mod save_attempt_settlement;

pub use accounts_part::{decode_accounts_part, encode_accounts_part, AccountsPartV1};
pub use generation_part_set::GenerationPartSetV1;
pub use manifest::{decode_manifest, encode_manifest, GenerationManifest, PartDescriptor};
pub use placeholder::{
    decode_domain_placeholder, encode_domain_placeholder, DomainPlaceholderV1, GenerationDomain,
};
pub use publication_recovery::PublicationRecoveryV1;
pub use publication_save_attempt::{PublicationSaveAttemptSidecarV1, SAVE_ATTEMPT_SIDECAR_KEY};
pub use root::{
    decode_root, encode_root, CompatibilitySeal, DiagnosticsSummary, EconomySampleSeal,
    RecoveryRef, RiskPolicy, RootCommitId, RootEnvelope, RootMetadata, TerminalLifecycle,
    TerminalState,
};
pub use root_last_loader::{
    LoadedGenerationSelectionV1, LoadedGenerationV1, RootLastLoadFailureCodeV1,
    RootLastLoadFailureV1, RootLastLoadResultV1, RootLastLoaderV1,
};
pub use root_last_publisher::{
    PublicationRollbackStatusV1, PublicationTextStoreV1, PublishedRootV1, RootLastPublisherV1,
    RootPublicationFailureCodeV1, RootPublicationFailureV1,
};
pub use root_publication_plan::{
    GenerationRootPublicationPlanV1, PublicationWriteKindV1, PublicationWriteV1,
};
pub use save_attempt_recovery::{
    decode_save_attempt_recovery, encode_save_attempt_recovery, RecoveryRecordStateV1,
    SaveAdjudicationDecisionV1, SaveAttemptPhaseV1, SaveAttemptRecoveryRecordV1,
    SaveCallbackEvidenceV1, SaveCallbackOutcomeV1, SaveDiskEvidenceKindV1, SaveDiskEvidenceV1,
    SaveStorageProgressV1, SaveWriteModeV1,
};
pub use save_attempt_settlement::{
    SaveAttemptSettlementCasV1, SaveAttemptSettlementRequestV1, SaveAttemptSettlementResultV1,
    SaveAttemptSettlementStatusV1,
};

const HASH_DOMAIN: &str = "SXB_RUNTIME_ACCOUNTS_PART_V1";

/// 稳定 StateStore part 错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StateStoreError {
    code: StateStoreErrorCode,
    diagnostic: Option<String>,
}

impl StateStoreError {
    pub(crate) fn new(code: StateStoreErrorCode, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: Some(diagnostic.into()),
        }
    }

    /// 返回稳定错误代码。
    #[must_use]
    pub const fn code(&self) -> StateStoreErrorCode {
        self.code
    }

    /// 返回可选诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> Option<&str> {
        self.diagnostic.as_deref()
    }
}

impl Display for StateStoreError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self.code {
            StateStoreErrorCode::InvalidIdentity => "invalid StateStore identity",
            StateStoreErrorCode::InvalidComponent => "invalid StateStore component identity",
            StateStoreErrorCode::InvalidHash => "invalid StateStore hash",
            StateStoreErrorCode::InvalidJson => "invalid StateStore JSON",
            StateStoreErrorCode::InvalidField => "invalid StateStore field",
        })?;
        if let Some(diagnostic) = &self.diagnostic {
            write!(formatter, ": {diagnostic}")?;
        }
        Ok(())
    }
}

impl Error for StateStoreError {}

/// 稳定 StateStore 错误类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum StateStoreErrorCode {
    /// 运行时或 代身份是 无效。
    InvalidIdentity,
    /// 组件身份是空, duplicated, 或无效。
    InvalidComponent,
    /// 必需哈希不是小写 SHA-256。
    InvalidHash,
    /// JSON 文档是 syntactically 无效。
    InvalidJson,
    /// 必需 JSON 字段或 schema 结构是无效。
    InvalidField,
}

/// 不可变 ACCOUNTS generation-part 身份且哈希 envelope。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AccountsPartStateV1 {
    runtime_id: String,
    generation_id: GenerationId,
    component_ids: Vec<String>,
    composition_hash: String,
    reservation_policy_hash: String,
    positions_state_hash: String,
    orders_state_hash: String,
    ledger_state_hash: String,
    state_hash: String,
}

impl AccountsPartStateV1 {
    /// 创建一个完整地已校验 ACCOUNTS part envelope。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        runtime_id: String,
        generation_id: GenerationId,
        component_ids: Vec<String>,
        composition_hash: String,
        reservation_policy_hash: String,
        positions_state_hash: String,
        orders_state_hash: String,
        ledger_state_hash: String,
    ) -> Result<Self, StateStoreError> {
        let runtime_id = require_identifier(runtime_id, "runtime_id", 128)?;
        if component_ids.is_empty() {
            return Err(error(
                StateStoreErrorCode::InvalidComponent,
                "component_ids must not be empty",
            ));
        }
        let mut seen = BTreeSet::new();
        let mut checked_components = Vec::with_capacity(component_ids.len());
        for component in component_ids {
            let checked = require_identifier(component, "component_id", 192)?;
            if !seen.insert(checked.clone()) {
                return Err(error(
                    StateStoreErrorCode::InvalidComponent,
                    "component_ids must not contain duplicates",
                ));
            }
            checked_components.push(checked);
        }
        let mut state = Self {
            runtime_id,
            generation_id,
            component_ids: checked_components,
            composition_hash: require_sha256(composition_hash, "composition_hash")?,
            reservation_policy_hash: require_sha256(
                reservation_policy_hash,
                "reservation_policy_hash",
            )?,
            positions_state_hash: require_sha256(positions_state_hash, "positions_state_hash")?,
            orders_state_hash: require_sha256(orders_state_hash, "orders_state_hash")?,
            ledger_state_hash: require_sha256(ledger_state_hash, "ledger_state_hash")?,
            state_hash: String::new(),
        };
        state.state_hash = state.compute_hash();
        Ok(state)
    }

    /// 返回运行时身份。
    #[must_use]
    pub fn runtime_id(&self) -> &str {
        &self.runtime_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回组件身份在 declaration 订单。
    #[must_use]
    pub fn component_ids(&self) -> &[String] {
        &self.component_ids
    }

    /// 返回组合哈希。
    #[must_use]
    pub fn composition_hash(&self) -> &str {
        &self.composition_hash
    }

    /// 返回预占-策略哈希。
    #[must_use]
    pub fn reservation_policy_hash(&self) -> &str {
        &self.reservation_policy_hash
    }

    /// 返回持仓状态哈希。
    #[must_use]
    pub fn positions_state_hash(&self) -> &str {
        &self.positions_state_hash
    }

    /// 返回订单状态哈希。
    #[must_use]
    pub fn orders_state_hash(&self) -> &str {
        &self.orders_state_hash
    }

    /// 返回账本状态哈希。
    #[must_use]
    pub fn ledger_state_hash(&self) -> &str {
        &self.ledger_state_hash
    }

    /// 返回 ACCOUNTS part 状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回规范物理键用于 diagnostics。
    #[must_use]
    pub fn part_key(&self) -> String {
        format!("sector_bourse.gen.{}.accounts", self.generation_id)
    }

    /// 重新计算状态哈希从 当前字段。
    #[must_use]
    pub fn recompute_state_hash(&self) -> String {
        self.compute_hash()
    }

    fn compute_hash(&self) -> String {
        let mut fields = String::new();
        append_hash_field(&mut fields, HASH_DOMAIN);
        append_hash_field(&mut fields, &self.runtime_id);
        append_hash_field(&mut fields, &self.generation_id.to_string());
        append_hash_field(&mut fields, &self.component_ids.len().to_string());
        for component_id in &self.component_ids {
            append_hash_field(&mut fields, component_id);
        }
        append_hash_field(&mut fields, &self.composition_hash);
        append_hash_field(&mut fields, &self.reservation_policy_hash);
        append_hash_field(&mut fields, &self.positions_state_hash);
        append_hash_field(&mut fields, &self.orders_state_hash);
        append_hash_field(&mut fields, &self.ledger_state_hash);
        format!("sha256:{}", lower_hex(Sha256::digest(fields.as_bytes())))
    }
}

fn append_hash_field(target: &mut String, value: &str) {
    target.push_str(&value.len().to_string());
    target.push(':');
    target.push_str(value);
    target.push('|');
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, StateStoreError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            format!("{label} must be visible ASCII without spaces and within length limits"),
        ));
    }
    Ok(value)
}

fn require_sha256(value: String, label: &str) -> Result<String, StateStoreError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            format!("{label} must be lower-case SHA-256"),
        ));
    }
    Ok(value)
}

pub(crate) fn lower_hex(bytes: impl AsRef<[u8]>) -> String {
    let bytes = bytes.as_ref();
    let mut result = String::with_capacity(bytes.len().saturating_mul(2));
    for value in bytes {
        result.push(char::from_digit(u32::from(value >> 4), 16).unwrap_or('0'));
        result.push(char::from_digit(u32::from(value & 0x0f), 16).unwrap_or('0'));
    }
    result
}

pub(crate) fn error(code: StateStoreErrorCode, diagnostic: impl Into<String>) -> StateStoreError {
    StateStoreError::new(code, diagnostic)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = include_str!("../../../fixtures/statestore/accounts-part-v1.properties");

    fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn sample() -> Result<AccountsPartStateV1, Box<dyn std::error::Error>> {
        Ok(AccountsPartStateV1::new(
            "runtime-test".to_owned(),
            GenerationId::parse("0000000001")?,
            vec![
                "org.sectorbourse.ledger".to_owned(),
                "org.sectorbourse.orders".to_owned(),
                "org.sectorbourse.positions".to_owned(),
            ],
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".to_owned(),
            "30150d14607824e858dad7e091bd782cd3b5b26cfd798656b32c7277e10578d1".to_owned(),
            "cce21278d7ffee387aa19717d7ce5cd486c31c1d06e48acee9065d3cc04d286b".to_owned(),
            "2651d668103b32781a27d01df016260ec13afa38010665f090cb70700c72349c".to_owned(),
            "6ca57a85a7bd4eedbf857dcf3d2f0217a84302e6f3cd6ffb39a76ba2bb0f6f06".to_owned(),
        )?)
    }

    #[test]
    fn accounts_part_hash_matches_java() -> Result<(), Box<dyn std::error::Error>> {
        let state = sample()?;
        assert_eq!(state.state_hash(), value("stateHash")?);
        assert_eq!(state.recompute_state_hash(), value("stateHash")?);
        assert_eq!(state.part_key(), "sector_bourse.gen.0000000001.accounts");
        Ok(())
    }

    #[test]
    fn duplicate_components_and_bad_hashes_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
        let duplicate = AccountsPartStateV1::new(
            "runtime-test".to_owned(),
            GenerationId::parse("0000000001")?,
            vec!["component-a".to_owned(), "component-a".to_owned()],
            "a".repeat(64),
            "b".repeat(64),
            "c".repeat(64),
            "d".repeat(64),
            "e".repeat(64),
        );
        assert!(duplicate.is_err());
        let bad_hash = AccountsPartStateV1::new(
            "runtime-test".to_owned(),
            GenerationId::parse("0000000001")?,
            vec!["component-a".to_owned()],
            "not-a-hash".to_owned(),
            "b".repeat(64),
            "c".repeat(64),
            "d".repeat(64),
            "e".repeat(64),
        );
        assert!(bad_hash.is_err());
        Ok(())
    }
}
