//! 已验证六域 PartSet 和根 envelope 到根最后写入物理计划的转换。
//!
//! 计划要求根非终止、引用同一 generation，并嵌入由 PartSet 精确派生的清单。写入按冻结域顺序
//! 排列，可选 sidecar 在前、可选恢复证据在根前，规范根始终最后；计划最多包含九个写入。
//!
//! 本模块只做规划，不写文件或持久化映射、不执行回读、不调用 JNI，也不能自行选择活动代。物理
//! 写入器仍必须实现稳定回读、逆序回滚和业务写入屏障。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::generation_part_set::GenerationPartSetV1;
use super::manifest::GenerationManifest;
use super::placeholder::GenerationDomain;
use super::publication_recovery::PublicationRecoveryV1;
use super::publication_save_attempt::PublicationSaveAttemptSidecarV1;
use super::root::{decode_root, encode_root, RootEnvelope};
use super::{error, StateStoreError, StateStoreErrorCode};
use sxb_types::GenerationId;

const ROOT_KEY: &str = "sector_bourse.root";
const MAX_PLAN_WRITE_COUNT: usize = 9;
const JAVA_DOMAIN_ORDER: [GenerationDomain; 6] = [
    GenerationDomain::Market,
    GenerationDomain::Accounts,
    GenerationDomain::Companies,
    GenerationDomain::Corporate,
    GenerationDomain::History,
    GenerationDomain::Journal,
];

/// 稳定写入类别在 一个根最后写入代 计划。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PublicationWriteKindV1 {
    /// 可选独立保存尝试 sidecar, 已写入之前代部分。
    SaveAttemptSidecar,
    /// 一个精确 generation-domain 载荷。
    GenerationPart(GenerationDomain),
    /// 可选精确恢复证据 referenced 由根。
    Recovery,
    /// 最终规范根 envelope。
    Root,
}

/// 一个不可变物理键/值操作。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PublicationWriteV1 {
    kind: PublicationWriteKindV1,
    key: String,
    text: String,
}

impl PublicationWriteV1 {
    /// 返回写入类别。
    #[must_use]
    pub const fn kind(&self) -> PublicationWriteKindV1 {
        self.kind
    }

    /// 返回精确 persistent-data 键。
    #[must_use]
    pub fn key(&self) -> &str {
        &self.key
    }

    /// 返回精确 UTF-8 文本已写入到键。
    #[must_use]
    pub fn text(&self) -> &str {
        &self.text
    }
}

/// 不可变 business-generation 发布计划带有根已写入最后。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GenerationRootPublicationPlanV1 {
    generation_id: GenerationId,
    manifest: GenerationManifest,
    root_commit_id: String,
    writes: Vec<PublicationWriteV1>,
}

impl GenerationRootPublicationPlanV1 {
    /// 构建一个 seven-write 计划不包含恢复之后 proving 根/清单/part-set 身份。
    ///
    /// # 错误
    ///
    /// 返回无效-组件或 无效-哈希错误当 根是 终态, 引用
    /// 不同代, 或 embeds 清单 other 比一个派生从 PartSet。
    pub fn new(
        part_set: &GenerationPartSetV1,
        root: &RootEnvelope,
    ) -> Result<Self, StateStoreError> {
        Self::new_with_recovery(part_set, root, None)
    }

    /// 构建一个 seven- 或 eight-write 计划带有可选恢复证据且无 sidecar。
    ///
    /// # 错误
    ///
    /// 返回无效-组件或 无效-哈希错误当 根是 终态, 引用
    /// 不同代, embeds 不同清单, 或 disagrees 带有恢复 presence/哈希。
    pub fn new_with_recovery(
        part_set: &GenerationPartSetV1,
        root: &RootEnvelope,
        recovery: Option<&PublicationRecoveryV1>,
    ) -> Result<Self, StateStoreError> {
        Self::new_with_auxiliary(part_set, root, recovery, None)
    }

    /// 构建一个 seven-到-nine-write 计划带有可选 sidecar 且恢复证据。
    ///
    /// # 错误
    ///
    /// 返回无效-组件或 无效-哈希错误当 根代/清单/恢复
    /// fences disagree.
    pub fn new_with_auxiliary(
        part_set: &GenerationPartSetV1,
        root: &RootEnvelope,
        recovery: Option<&PublicationRecoveryV1>,
        save_attempt: Option<&PublicationSaveAttemptSidecarV1>,
    ) -> Result<Self, StateStoreError> {
        let root_text = encode_root(root);
        let verified_root = decode_root(&root_text)?;
        let active = verified_root.active_generation().ok_or_else(|| {
            error(
                StateStoreErrorCode::InvalidComponent,
                "publication root must reference an active generation",
            )
        })?;
        if active.generation_id() != part_set.generation_id() {
            return Err(error(
                StateStoreErrorCode::InvalidIdentity,
                "root active generation differs from the PartSet generation",
            ));
        }
        let expected_manifest = part_set.build_manifest(active.save_attempt_id().to_owned())?;
        if active != &expected_manifest {
            return Err(error(
                StateStoreErrorCode::InvalidHash,
                "root active manifest differs from the PartSet-derived manifest",
            ));
        }
        validate_recovery(&verified_root, recovery)?;

        let mut writes = Vec::with_capacity(MAX_PLAN_WRITE_COUNT);
        if let Some(save_attempt) = save_attempt {
            writes.push(PublicationWriteV1 {
                kind: PublicationWriteKindV1::SaveAttemptSidecar,
                key: save_attempt.key().to_owned(),
                text: save_attempt.text().to_owned(),
            });
        }
        for domain in JAVA_DOMAIN_ORDER {
            let text = part_set.part(domain).ok_or_else(|| {
                error(
                    StateStoreErrorCode::InvalidComponent,
                    format!(
                        "runtime generation domain is missing: {}",
                        domain.key_suffix()
                    ),
                )
            })?;
            writes.push(PublicationWriteV1 {
                kind: PublicationWriteKindV1::GenerationPart(domain),
                key: domain.key(part_set.generation_id()),
                text: text.to_owned(),
            });
        }
        if let Some(recovery) = recovery {
            writes.push(PublicationWriteV1 {
                kind: PublicationWriteKindV1::Recovery,
                key: "sector_bourse.recovery".to_owned(),
                text: recovery.text().to_owned(),
            });
        }
        writes.push(PublicationWriteV1 {
            kind: PublicationWriteKindV1::Root,
            key: ROOT_KEY.to_owned(),
            text: root_text,
        });
        Ok(Self {
            generation_id: part_set.generation_id(),
            manifest: expected_manifest,
            root_commit_id: verified_root.root_commit_id().value().to_owned(),
            writes,
        })
    }

    /// 返回代身份共享由每个 planned part。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回精确清单内嵌在 最终根。
    #[must_use]
    pub const fn manifest(&self) -> &GenerationManifest {
        &self.manifest
    }

    /// 返回候选根提交身份。
    #[must_use]
    pub fn root_commit_id(&self) -> &str {
        &self.root_commit_id
    }

    /// 返回有序写入带有根 最后。
    #[must_use]
    pub fn writes(&self) -> &[PublicationWriteV1] {
        &self.writes
    }
}

fn validate_recovery(
    root: &RootEnvelope,
    recovery: Option<&PublicationRecoveryV1>,
) -> Result<(), StateStoreError> {
    match (root.recovery_ref(), recovery) {
        (None, None) => Ok(()),
        (Some(_), None) => Err(error(
            StateStoreErrorCode::InvalidComponent,
            "root recovery reference requires exact recovery text",
        )),
        (None, Some(_)) => Err(error(
            StateStoreErrorCode::InvalidComponent,
            "recovery text cannot be published without a root recovery reference",
        )),
        (Some(reference), Some(recovery)) => {
            if reference.key() != "sector_bourse.recovery"
                || reference.recovery_schema_version() != recovery.schema_version()
                || reference.sha256_utf8() != recovery.sha256_utf8()
            {
                return Err(error(
                    StateStoreErrorCode::InvalidHash,
                    "root recovery reference differs from exact recovery evidence",
                ));
            }
            Ok(())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_root, GenerationPartSetV1, PublicationRecoveryV1, PublicationSaveAttemptSidecarV1,
        RecoveryRef, RootCommitId, RootEnvelope,
    };
    use std::collections::BTreeMap;

    const ROOT_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");

    #[test]
    fn plan_writes_six_parts_in_java_order_then_root_last() -> Result<(), Box<dyn std::error::Error>>
    {
        let set = runtime_part_set()?;
        let root = matching_root(&set)?;

        let plan = GenerationRootPublicationPlanV1::new(&set, &root)?;
        assert_eq!(plan.writes().len(), 7);
        assert_eq!(
            plan.writes()
                .iter()
                .map(PublicationWriteV1::kind)
                .collect::<Vec<_>>(),
            vec![
                PublicationWriteKindV1::GenerationPart(GenerationDomain::Market),
                PublicationWriteKindV1::GenerationPart(GenerationDomain::Accounts),
                PublicationWriteKindV1::GenerationPart(GenerationDomain::Companies),
                PublicationWriteKindV1::GenerationPart(GenerationDomain::Corporate),
                PublicationWriteKindV1::GenerationPart(GenerationDomain::History),
                PublicationWriteKindV1::GenerationPart(GenerationDomain::Journal),
                PublicationWriteKindV1::Root,
            ]
        );
        assert_eq!(
            plan.writes().last().ok_or("missing root write")?.key(),
            ROOT_KEY
        );
        assert_eq!(plan.root_commit_id(), root.root_commit_id().value());
        assert_eq!(
            plan.manifest(),
            root.active_generation().ok_or("missing active")?
        );
        Ok(())
    }

    #[test]
    fn plan_rejects_root_with_manifest_that_does_not_match_parts(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let set = runtime_part_set()?;
        let mismatched_root = decode_root(ROOT_JSON.trim_end_matches(['\r', '\n']))?;
        let failure = match GenerationRootPublicationPlanV1::new(&set, &mismatched_root) {
            Ok(_) => return Err("mismatched root must not produce a publication plan".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), StateStoreErrorCode::InvalidHash);
        Ok(())
    }

    #[test]
    fn plan_rejects_unbound_root_commit_identity() -> Result<(), Box<dyn std::error::Error>> {
        let set = runtime_part_set()?;
        let root = matching_root(&set)?;
        let tampered =
            root.with_root_commit_id(RootCommitId::parse(format!("sha256:{}", "0".repeat(64)))?);
        let failure = match GenerationRootPublicationPlanV1::new(&set, &tampered) {
            Ok(_) => return Err("tampered root commit must not produce a publication plan".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), StateStoreErrorCode::InvalidHash);
        Ok(())
    }

    #[test]
    fn optional_recovery_is_written_before_root() -> Result<(), Box<dyn std::error::Error>> {
        let set = runtime_part_set()?;
        let recovery = PublicationRecoveryV1::new(
            "{\"recovery_schema_version\":1,\"payload\":\"exact\"}".into(),
        )?;
        let root = matching_root_with_recovery(&set, Some(&recovery))?;
        let plan =
            GenerationRootPublicationPlanV1::new_with_recovery(&set, &root, Some(&recovery))?;
        assert_eq!(plan.writes().len(), 8);
        assert_eq!(plan.writes()[6].kind(), PublicationWriteKindV1::Recovery);
        assert_eq!(plan.writes()[6].key(), "sector_bourse.recovery");
        assert_eq!(plan.writes()[6].text(), recovery.text());
        assert_eq!(plan.writes()[7].kind(), PublicationWriteKindV1::Root);
        Ok(())
    }

    #[test]
    fn save_attempt_sidecar_is_written_first() -> Result<(), Box<dyn std::error::Error>> {
        let set = runtime_part_set()?;
        let root = matching_root(&set)?;
        let sidecar =
            PublicationSaveAttemptSidecarV1::new("{\"schema_version\":1}".to_owned(), |_| Ok(()))?;
        let plan =
            GenerationRootPublicationPlanV1::new_with_auxiliary(&set, &root, None, Some(&sidecar))?;
        assert_eq!(plan.writes().len(), 8);
        assert_eq!(
            plan.writes()[0].kind(),
            PublicationWriteKindV1::SaveAttemptSidecar
        );
        assert_eq!(plan.writes()[0].key(), "sector_bourse.save_attempt");
        assert_eq!(plan.writes()[0].text(), sidecar.text());
        assert_eq!(plan.writes()[7].kind(), PublicationWriteKindV1::Root);
        Ok(())
    }

    fn matching_root(
        set: &GenerationPartSetV1,
    ) -> Result<RootEnvelope, Box<dyn std::error::Error>> {
        matching_root_with_recovery(set, None)
    }

    fn matching_root_with_recovery(
        set: &GenerationPartSetV1,
        recovery: Option<&PublicationRecoveryV1>,
    ) -> Result<RootEnvelope, Box<dyn std::error::Error>> {
        let root_for_required_manifest = decode_root(ROOT_JSON.trim_end_matches(['\r', '\n']))?;
        let all_six_manifest = set.build_manifest("save-attempt-7".to_owned())?;
        let recovery_ref = match recovery {
            Some(value) => Some(RecoveryRef::create(
                value.schema_version(),
                value.sha256_utf8().to_owned(),
            )?),
            None => None,
        };
        Ok(RootEnvelope::draft(
            root_for_required_manifest.root_schema_version(),
            5,
            1,
            1,
            12,
            root_for_required_manifest.metadata().clone(),
            Some(all_six_manifest),
            root_for_required_manifest.previous_generation().cloned(),
            recovery_ref,
            None,
        )?
        .bind_root_commit_id()?)
    }

    fn runtime_part_set() -> Result<GenerationPartSetV1, Box<dyn std::error::Error>> {
        let parts = BTreeMap::from([
            (
                GenerationDomain::Accounts,
                "{\"payload\":\"accounts\"}".to_owned(),
            ),
            (
                GenerationDomain::Companies,
                "{\"payload\":\"公司🙂\"}".to_owned(),
            ),
            (
                GenerationDomain::Corporate,
                "{\"payload\":\"corporate\"}".to_owned(),
            ),
            (
                GenerationDomain::History,
                "{\"payload\":\"history\"}".to_owned(),
            ),
            (
                GenerationDomain::Journal,
                "{\"payload\":\"journal\"}".to_owned(),
            ),
            (
                GenerationDomain::Market,
                "{\"payload\":\"market\"}".to_owned(),
            ),
        ]);
        Ok(GenerationPartSetV1::new(
            GenerationId::parse("0000000007")?,
            parts,
        )?)
    }
}
