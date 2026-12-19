//! 从文本映射稳定读取活动根、六域 part 和独立保存尝试 sidecar 的只读加载器。
//!
//! 加载器先稳定读取并验证根提交，再按清单读取精确六域载荷、恢复引用和 sidecar；活动代失败时
//! 只能选择完整的上一代清单并标记只读。缺失根、旧格式、孤儿证据和终态根分别返回稳定分类。
//!
//! 本模块不写存储、不访问文件、Starsector、JNI、存档回调或进程锁。真实映射的读写竞态、CAS
//! sidecar 结算和进程崩溃后的业务恢复仍待宿主适配器证明。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use super::generation_part_set::GenerationPartSetV1;
use super::manifest::{GenerationManifest, PartDescriptor};
use super::placeholder::GenerationDomain;
use super::publication_recovery::PublicationRecoveryV1;
use super::publication_save_attempt::SAVE_ATTEMPT_SIDECAR_KEY;
use super::root::{decode_root, RootEnvelope};
use super::root_last_publisher::PublicationTextStoreV1;
use super::save_attempt_recovery::{decode_save_attempt_recovery, SaveAttemptRecoveryRecordV1};
use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_types::GenerationId;

const ROOT_KEY: &str = "sector_bourse.root";
const RECOVERY_KEY: &str = "sector_bourse.recovery";
const LEGACY_STATE_KEY: &str = "legacy_external_state";
const SECTOR_BOURSE_PREFIX: &str = "sector_bourse.";
const GENERATION_PREFIX: &str = "sector_bourse.gen.";
const RUNTIME_DOMAINS: [GenerationDomain; 6] = [
    GenerationDomain::Market,
    GenerationDomain::Accounts,
    GenerationDomain::Companies,
    GenerationDomain::Corporate,
    GenerationDomain::History,
    GenerationDomain::Journal,
];

/// 稳定类别用于一个 active-generation 读取失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RootLastLoadFailureCodeV1 {
    /// port 读取失败。
    StoreRead,
    /// 同一键的两次立即读取结果不一致。
    UnstableRead,
    /// 规范根键缺失。
    RootMissing,
    /// 根 decoding, schema, 或规范提交校验失败。
    RootInvalid,
    /// 非终态根没有活动 generation。
    ActiveManifestMissing,
    /// 一个运行时域 part 曾缺失。
    PartMissing,
    /// part 描述符或完整运行时清单不一致。
    PartMismatch,
    /// 恢复载荷的存在性、schema 或哈希与根引用不一致。
    RecoveryMismatch,
    /// 独立 sidecar 失败严格编解码器或生命周期校验。
    SaveAttemptInvalid,
    /// 存在未知 `sector_bourse` 命名空间键，无法确定唯一 generation。
    UnknownEvidence,
    /// 终态根 仍有 旧版状态或 保留代 证据。
    RevivalBlocked,
}

/// 一个 active-generation load 失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RootLastLoadFailureV1 {
    code: RootLastLoadFailureCodeV1,
    diagnostic: String,
}

impl RootLastLoadFailureV1 {
    /// 返回稳定失败类别。
    #[must_use]
    pub const fn code(&self) -> RootLastLoadFailureCodeV1 {
        self.code
    }

    /// 返回有界诊断。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for RootLastLoadFailureV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?}: {}", self.code, self.diagnostic)
    }
}

impl Error for RootLastLoadFailureV1 {}

/// 代已选择从 一个规范非终态根。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum LoadedGenerationSelectionV1 {
    /// 活动代已校验且是 writable。
    Active,
    /// 活动 generation 校验失败，已选择完整的前一清单并标记为只读。
    ReadOnlyPrevious {
        /// 稳定诊断从 失败活动代。
        active_diagnostic: String,
    },
}

/// 完整地已校验代值已选择从一个文本-map port。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LoadedGenerationV1 {
    root: RootEnvelope,
    manifest: GenerationManifest,
    part_set: GenerationPartSetV1,
    selection: LoadedGenerationSelectionV1,
    recovery: Option<PublicationRecoveryV1>,
    save_attempt_text: Option<String>,
    save_attempt_record: Option<SaveAttemptRecoveryRecordV1>,
}

impl LoadedGenerationV1 {
    /// 返回已解码活动根。
    #[must_use]
    pub const fn root(&self) -> &RootEnvelope {
        &self.root
    }

    /// 返回已选择清单。
    #[must_use]
    pub const fn manifest(&self) -> &GenerationManifest {
        &self.manifest
    }

    /// 返回精确六域运行时 PartSet。
    #[must_use]
    pub const fn part_set(&self) -> &GenerationPartSetV1 {
        &self.part_set
    }

    /// 返回活动或读取-仅-先前 selection 证据。
    #[must_use]
    pub const fn selection(&self) -> &LoadedGenerationSelectionV1 {
        &self.selection
    }

    /// 返回已校验可选恢复证据。
    #[must_use]
    pub const fn recovery(&self) -> Option<&PublicationRecoveryV1> {
        self.recovery.as_ref()
    }

    /// 返回精确独立 sidecar 文本。
    #[must_use]
    pub fn save_attempt_text(&self) -> Option<&str> {
        self.save_attempt_text.as_deref()
    }

    /// 返回严格已解码 sidecar 记录。
    #[must_use]
    pub const fn save_attempt_record(&self) -> Option<&SaveAttemptRecoveryRecordV1> {
        self.save_attempt_record.as_ref()
    }
}

/// 结果的 selecting 一个规范根结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum RootLastLoadResultV1 {
    /// 无规范根, 旧版状态, 或 sector_bourse 证据存在。
    New,
    /// 完整活动或 读取-仅-先前代 曾已选择。
    Generation(Box<LoadedGenerationV1>),
    /// 根是 规范终态墓碑。
    Decommissioned {
        /// 已校验终态根。
        root: Box<RootEnvelope>,
    },
    /// 根是缺失 but sector_bourse 代/恢复证据保持。
    OrphanReadOnly,
    /// 根是缺失当旧版 mod 状态仍要求 migration。
    MigrationRequiredReadOnly,
}

/// Stateless reader 用于当前活动根最后写入代。
pub struct RootLastLoaderV1;

impl RootLastLoaderV1 {
    /// 加载一个 generation，要求它是非终态的可写或只读代。
    ///
    /// # 错误
    ///
    /// 对不稳定读取、无效根、缺失 part、描述符不匹配或恢复证据不一致返回强类型失败。
    pub fn load(
        store: &mut dyn PublicationTextStoreV1,
    ) -> Result<LoadedGenerationV1, RootLastLoadFailureV1> {
        match Self::load_outcome(store)? {
            RootLastLoadResultV1::Generation(generation) => Ok(*generation),
            RootLastLoadResultV1::Decommissioned { .. } => Err(failure(
                RootLastLoadFailureCodeV1::ActiveManifestMissing,
                "root is decommissioned and has no generation",
            )),
            RootLastLoadResultV1::New => Err(failure(
                RootLastLoadFailureCodeV1::RootMissing,
                "store has no canonical root",
            )),
            RootLastLoadResultV1::OrphanReadOnly => Err(failure(
                RootLastLoadFailureCodeV1::RootMissing,
                "store contains orphan sector_bourse evidence",
            )),
            RootLastLoadResultV1::MigrationRequiredReadOnly => Err(failure(
                RootLastLoadFailureCodeV1::RootMissing,
                "store requires legacy-state migration",
            )),
        }
    }

    /// 加载结果，并区分规范 generation 与终态根结果。
    ///
    /// # 错误
    ///
    /// 对不稳定读取、无效根、缺失 part、描述符不匹配或恢复证据不一致返回强类型失败。
    pub fn load_outcome(
        store: &mut dyn PublicationTextStoreV1,
    ) -> Result<RootLastLoadResultV1, RootLastLoadFailureV1> {
        let keys = store.keys().map_err(|diagnostic| {
            failure(
                RootLastLoadFailureCodeV1::StoreRead,
                format!("key enumeration failed: {diagnostic}"),
            )
        })?;
        if has_unknown_sector_bourse_key(&keys) {
            return Err(failure(
                RootLastLoadFailureCodeV1::UnknownEvidence,
                "unknown sector_bourse namespace key is present",
            ));
        }
        let has_legacy_state = keys.iter().any(|key| key == LEGACY_STATE_KEY);
        let has_retained_generation = keys.iter().any(|key| key.starts_with(GENERATION_PREFIX));
        let has_sector_bourse_evidence =
            keys.iter().any(|key| key.starts_with(SECTOR_BOURSE_PREFIX));

        let root_text = match stable_read(store, ROOT_KEY)? {
            Some(root_text) => root_text,
            None if has_legacy_state => {
                return Ok(RootLastLoadResultV1::MigrationRequiredReadOnly);
            }
            None if has_sector_bourse_evidence => {
                return Ok(RootLastLoadResultV1::OrphanReadOnly);
            }
            None => return Ok(RootLastLoadResultV1::New),
        };
        let root = decode_root(&root_text).map_err(|error| {
            failure(
                RootLastLoadFailureCodeV1::RootInvalid,
                format!("root decode failed: {error}"),
            )
        })?;
        let recovery = match root.recovery_ref() {
            Some(reference) => {
                let text = stable_read(store, RECOVERY_KEY)?.ok_or_else(|| {
                    failure(
                        RootLastLoadFailureCodeV1::RecoveryMismatch,
                        "root references recovery but the payload is absent",
                    )
                })?;
                let recovery = PublicationRecoveryV1::new(text).map_err(|error| {
                    failure(
                        RootLastLoadFailureCodeV1::RecoveryMismatch,
                        error.to_string(),
                    )
                })?;
                if reference.recovery_schema_version() != recovery.schema_version()
                    || reference.sha256_utf8() != recovery.sha256_utf8()
                {
                    return Err(failure(
                        RootLastLoadFailureCodeV1::RecoveryMismatch,
                        "recovery schema or hash differs from root reference",
                    ));
                }
                Some(recovery)
            }
            None => None,
        };
        let save_attempt_text = stable_read(store, SAVE_ATTEMPT_SIDECAR_KEY)?;
        let save_attempt_record = save_attempt_text
            .as_deref()
            .map(decode_save_attempt_recovery)
            .transpose()
            .map_err(|error| {
                failure(
                    RootLastLoadFailureCodeV1::SaveAttemptInvalid,
                    error.to_string(),
                )
            })?;
        if root.terminal().is_some() {
            if has_legacy_state || has_retained_generation {
                return Err(failure(
                    RootLastLoadFailureCodeV1::RevivalBlocked,
                    "terminal root retains legacy or generation evidence",
                ));
            }
            return Ok(RootLastLoadResultV1::Decommissioned {
                root: Box::new(root),
            });
        }

        let (manifest, part_set, selection) = match root.active_generation() {
            Some(active) => match load_manifest(store, active) {
                Ok(part_set) => (
                    active.clone(),
                    part_set,
                    LoadedGenerationSelectionV1::Active,
                ),
                Err(active_failure) => match root.previous_generation() {
                    Some(previous) => match load_manifest(store, previous) {
                        Ok(part_set) => (
                            previous.clone(),
                            part_set,
                            LoadedGenerationSelectionV1::ReadOnlyPrevious {
                                active_diagnostic: active_failure.diagnostic,
                            },
                        ),
                        Err(_) => return Err(active_failure),
                    },
                    None => return Err(active_failure),
                },
            },
            None => match root.previous_generation() {
                Some(previous) => {
                    let part_set = load_manifest(store, previous)?;
                    (
                        previous.clone(),
                        part_set,
                        LoadedGenerationSelectionV1::ReadOnlyPrevious {
                            active_diagnostic: "active generation is missing".to_owned(),
                        },
                    )
                }
                None => {
                    return Err(failure(
                        RootLastLoadFailureCodeV1::ActiveManifestMissing,
                        "root has neither active nor previous generation",
                    ));
                }
            },
        };

        Ok(RootLastLoadResultV1::Generation(Box::new(
            LoadedGenerationV1 {
                root,
                manifest,
                part_set,
                selection,
                recovery,
                save_attempt_text,
                save_attempt_record,
            },
        )))
    }
}

fn load_manifest(
    store: &mut dyn PublicationTextStoreV1,
    manifest: &GenerationManifest,
) -> Result<GenerationPartSetV1, RootLastLoadFailureV1> {
    let mut parts = BTreeMap::new();
    for domain in RUNTIME_DOMAINS {
        let key = domain.key(manifest.generation_id());
        let text = stable_read(store, &key)?.ok_or_else(|| {
            failure(
                RootLastLoadFailureCodeV1::PartMissing,
                format!("generation part is missing: {}", domain.key_suffix()),
            )
        })?;
        let actual = PartDescriptor::describe(manifest.generation_id(), domain, &text)
            .map_err(state_store_failure)?;
        let expected = manifest.part(domain).ok_or_else(|| {
            failure(
                RootLastLoadFailureCodeV1::PartMismatch,
                format!("manifest part is missing: {}", domain.key_suffix()),
            )
        })?;
        if expected != &actual {
            return Err(failure(
                RootLastLoadFailureCodeV1::PartMismatch,
                format!("manifest descriptor differs for {}", domain.key_suffix()),
            ));
        }
        parts.insert(domain, text);
    }
    let part_set =
        GenerationPartSetV1::new(manifest.generation_id(), parts).map_err(state_store_failure)?;
    let derived_manifest = part_set
        .build_manifest(manifest.save_attempt_id().to_owned())
        .map_err(state_store_failure)?;
    if &derived_manifest != manifest {
        return Err(failure(
            RootLastLoadFailureCodeV1::PartMismatch,
            "manifest differs from the six-domain PartSet",
        ));
    }
    Ok(part_set)
}

fn stable_read(
    store: &mut dyn PublicationTextStoreV1,
    key: &str,
) -> Result<Option<String>, RootLastLoadFailureV1> {
    let first = store.get(key).map_err(|diagnostic| {
        failure(
            RootLastLoadFailureCodeV1::StoreRead,
            format!("read failed for {key}: {diagnostic}"),
        )
    })?;
    let second = store.get(key).map_err(|diagnostic| {
        failure(
            RootLastLoadFailureCodeV1::StoreRead,
            format!("read failed for {key}: {diagnostic}"),
        )
    })?;
    if first != second {
        return Err(failure(
            RootLastLoadFailureCodeV1::UnstableRead,
            format!("two reads differ for {key}"),
        ));
    }
    Ok(first)
}

fn has_unknown_sector_bourse_key(keys: &[String]) -> bool {
    keys.iter().any(|key| {
        key.starts_with(SECTOR_BOURSE_PREFIX)
            && key != ROOT_KEY
            && key != RECOVERY_KEY
            && key != SAVE_ATTEMPT_SIDECAR_KEY
            && generation_id_of(key).is_none()
    })
}

fn generation_id_of(key: &str) -> Option<GenerationId> {
    let remainder = key.strip_prefix(GENERATION_PREFIX)?;
    let (generation_text, domain_text) = remainder.rsplit_once('.')?;
    let generation = GenerationId::parse(generation_text).ok()?;
    let domain = GenerationDomain::from_key_suffix(domain_text)?;
    (key == domain.key(generation)).then_some(generation)
}

fn state_store_failure(error: super::StateStoreError) -> RootLastLoadFailureV1 {
    failure(RootLastLoadFailureCodeV1::PartMismatch, error.to_string())
}

fn failure(
    code: RootLastLoadFailureCodeV1,
    diagnostic: impl Into<String>,
) -> RootLastLoadFailureV1 {
    RootLastLoadFailureV1 {
        code,
        diagnostic: diagnostic.into(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_root, decode_save_attempt_recovery, encode_root, GenerationRootPublicationPlanV1,
        PublicationSaveAttemptSidecarV1, RecoveryRef, RootEnvelope, RootLastPublisherV1,
    };
    use sxb_types::GenerationId;

    const ROOT_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");
    const TERMINAL_JSON: &str =
        include_str!("../../../fixtures/statestore/root-envelope-terminal-v1.json");
    const RECORD_JSON: &str = include_str!("../../../fixtures/save/save-attempt-recovery-v1.json");

    #[test]
    fn loads_published_active_generation_with_auxiliary_evidence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (plan, recovery, sidecar) = publication_plan()?;
        let mut store = BTreeMap::new();
        RootLastPublisherV1::publish(&plan, &mut store)?;
        let loaded = RootLastLoaderV1::load(&mut store)?;
        assert_eq!(
            loaded.root().root_commit_id().value(),
            plan.root_commit_id()
        );
        assert_eq!(loaded.part_set().generation_id().to_string(), "0000000007");
        assert_eq!(loaded.selection(), &LoadedGenerationSelectionV1::Active);
        assert_eq!(loaded.recovery(), Some(&recovery));
        assert_eq!(loaded.save_attempt_text(), Some(sidecar.text()));
        let expected_record =
            decode_save_attempt_recovery(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        assert_eq!(
            loaded
                .save_attempt_record()
                .map(SaveAttemptRecoveryRecordV1::record_hash),
            Some(expected_record.record_hash())
        );
        Ok(())
    }

    #[test]
    fn missing_part_fails_closed() -> Result<(), Box<dyn std::error::Error>> {
        let (plan, _, _) = publication_plan()?;
        let mut store = BTreeMap::new();
        RootLastPublisherV1::publish(&plan, &mut store)?;
        store.remove(&GenerationDomain::Market.key(plan.generation_id()));
        let failure = match RootLastLoaderV1::load(&mut store) {
            Ok(_) => return Err("missing MARKET must not load".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), RootLastLoadFailureCodeV1::PartMissing);
        Ok(())
    }

    #[test]
    fn tampered_part_fails_descriptor_validation() -> Result<(), Box<dyn std::error::Error>> {
        let (plan, _, _) = publication_plan()?;
        let mut store = BTreeMap::new();
        RootLastPublisherV1::publish(&plan, &mut store)?;
        store.insert(
            GenerationDomain::Accounts.key(plan.generation_id()),
            "{}".to_owned(),
        );
        let failure = match RootLastLoaderV1::load(&mut store) {
            Ok(_) => return Err("tampered ACCOUNTS must not load".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), RootLastLoadFailureCodeV1::PartMismatch);
        Ok(())
    }

    #[test]
    fn invalid_recovery_fails_recovery_validation() -> Result<(), Box<dyn std::error::Error>> {
        let (plan, _, _) = publication_plan()?;
        let mut store = BTreeMap::new();
        RootLastPublisherV1::publish(&plan, &mut store)?;
        store.insert(
            RECOVERY_KEY.to_owned(),
            "{\"recovery_schema_version\":2}".to_owned(),
        );
        let failure = match RootLastLoaderV1::load(&mut store) {
            Ok(_) => return Err("invalid recovery must not load".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), RootLastLoadFailureCodeV1::RecoveryMismatch);
        Ok(())
    }

    #[test]
    fn active_failure_falls_back_to_read_only_previous() -> Result<(), Box<dyn std::error::Error>> {
        let (plan, previous, _, _) = publication_plan_with_previous()?;
        let mut store = BTreeMap::new();
        RootLastPublisherV1::publish(&plan, &mut store)?;
        for (domain, text) in previous.parts() {
            store.insert(domain.key(previous.generation_id()), text.clone());
        }
        store.insert(
            GenerationDomain::Market.key(plan.generation_id()),
            "{}".to_owned(),
        );
        let loaded = RootLastLoaderV1::load(&mut store)?;
        assert_eq!(loaded.manifest().generation_id().to_string(), "0000000006");
        assert_eq!(loaded.part_set(), &previous);
        match loaded.selection() {
            LoadedGenerationSelectionV1::ReadOnlyPrevious { active_diagnostic } => {
                assert!(!active_diagnostic.is_empty())
            }
            LoadedGenerationSelectionV1::Active => {
                return Err("invalid active generation must not select ACTIVE".into())
            }
        }
        Ok(())
    }

    #[test]
    fn terminal_root_returns_decommissioned_without_generation_load(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let root = terminal_root()?;
        let mut store = BTreeMap::new();
        store.insert(ROOT_KEY.to_owned(), encode_root(&root));
        match RootLastLoaderV1::load_outcome(&mut store)? {
            RootLastLoadResultV1::Decommissioned { root: loaded } => {
                assert_eq!(loaded.root_commit_id(), root.root_commit_id());
            }
            RootLastLoadResultV1::Generation(_) => {
                return Err("terminal root must not select a generation".into())
            }
            other => {
                return Err(format!("terminal root returned unexpected outcome: {other:?}").into())
            }
        }
        Ok(())
    }

    #[test]
    fn unknown_namespace_blocks_terminal_root_before_selection(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let root = terminal_root()?;
        let mut store = BTreeMap::new();
        store.insert(ROOT_KEY.to_owned(), encode_root(&root));
        store.insert("sector_bourse.unknown".to_owned(), "opaque".to_owned());
        let failure = match RootLastLoaderV1::load_outcome(&mut store) {
            Ok(_) => return Err("unknown namespace must block terminal root".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), RootLastLoadFailureCodeV1::UnknownEvidence);
        Ok(())
    }

    #[test]
    fn retained_generation_blocks_terminal_revival() -> Result<(), Box<dyn std::error::Error>> {
        let root = terminal_root()?;
        let mut store = BTreeMap::new();
        store.insert(ROOT_KEY.to_owned(), encode_root(&root));
        store.insert(
            GenerationDomain::Market.key(GenerationId::parse("0000000001")?),
            "retained".to_owned(),
        );
        let failure = match RootLastLoaderV1::load_outcome(&mut store) {
            Ok(_) => return Err("retained generation must block terminal revival".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), RootLastLoadFailureCodeV1::RevivalBlocked);
        Ok(())
    }

    #[test]
    fn legacy_state_blocks_terminal_revival() -> Result<(), Box<dyn std::error::Error>> {
        let root = terminal_root()?;
        let mut store = BTreeMap::new();
        store.insert(ROOT_KEY.to_owned(), encode_root(&root));
        store.insert(LEGACY_STATE_KEY.to_owned(), "legacy".to_owned());
        let failure = match RootLastLoaderV1::load_outcome(&mut store) {
            Ok(_) => return Err("legacy state must block terminal revival".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), RootLastLoadFailureCodeV1::RevivalBlocked);
        Ok(())
    }

    #[test]
    fn empty_store_returns_new() -> Result<(), Box<dyn std::error::Error>> {
        let mut store = BTreeMap::new();
        assert_eq!(
            RootLastLoaderV1::load_outcome(&mut store)?,
            RootLastLoadResultV1::New
        );
        Ok(())
    }

    #[test]
    fn legacy_only_store_requires_migration() -> Result<(), Box<dyn std::error::Error>> {
        let mut store = BTreeMap::new();
        store.insert(LEGACY_STATE_KEY.to_owned(), "legacy".to_owned());
        assert_eq!(
            RootLastLoaderV1::load_outcome(&mut store)?,
            RootLastLoadResultV1::MigrationRequiredReadOnly
        );
        Ok(())
    }

    #[test]
    fn rootless_recovery_is_orphan_read_only() -> Result<(), Box<dyn std::error::Error>> {
        let mut store = BTreeMap::new();
        store.insert(RECOVERY_KEY.to_owned(), "{}".to_owned());
        assert_eq!(
            RootLastLoaderV1::load_outcome(&mut store)?,
            RootLastLoadResultV1::OrphanReadOnly
        );
        Ok(())
    }

    #[test]
    fn invalid_sidecar_fails_strict_codec() -> Result<(), Box<dyn std::error::Error>> {
        let (plan, _, _) = publication_plan()?;
        let mut store = BTreeMap::new();
        RootLastPublisherV1::publish(&plan, &mut store)?;
        store.insert(
            SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
            "{\"schema_version\":1}".to_owned(),
        );
        let failure = match RootLastLoaderV1::load_outcome(&mut store) {
            Ok(_) => return Err("invalid sidecar must not load".into()),
            Err(failure) => failure,
        };
        assert_eq!(
            failure.code(),
            RootLastLoadFailureCodeV1::SaveAttemptInvalid
        );
        Ok(())
    }

    fn terminal_root() -> Result<RootEnvelope, Box<dyn std::error::Error>> {
        let template = decode_root(TERMINAL_JSON.trim_end_matches(['\r', '\n']))?;
        Ok(RootEnvelope::draft(
            template.root_schema_version(),
            5,
            1,
            1,
            13,
            template.metadata().clone(),
            None,
            None,
            None,
            template.terminal().cloned(),
        )?
        .bind_root_commit_id()?)
    }

    fn publication_plan() -> Result<
        (
            GenerationRootPublicationPlanV1,
            PublicationRecoveryV1,
            PublicationSaveAttemptSidecarV1,
        ),
        Box<dyn std::error::Error>,
    > {
        let parts = runtime_parts();
        let set = GenerationPartSetV1::new(GenerationId::parse("0000000007")?, parts)?;
        let recovery = PublicationRecoveryV1::new(
            "{\"recovery_schema_version\":1,\"payload\":\"exact\"}".into(),
        )?;
        let sidecar = valid_sidecar()?;
        let required_root = decode_root(ROOT_JSON.trim_end_matches(['\r', '\n']))?;
        let root = RootEnvelope::draft(
            required_root.root_schema_version(),
            5,
            1,
            1,
            12,
            required_root.metadata().clone(),
            Some(set.build_manifest("save-attempt-7".to_owned())?),
            None,
            Some(RecoveryRef::create(
                recovery.schema_version(),
                recovery.sha256_utf8().to_owned(),
            )?),
            None,
        )?
        .bind_root_commit_id()?;
        Ok((
            GenerationRootPublicationPlanV1::new_with_auxiliary(
                &set,
                &root,
                Some(&recovery),
                Some(&sidecar),
            )?,
            recovery,
            sidecar,
        ))
    }

    fn publication_plan_with_previous() -> Result<
        (
            GenerationRootPublicationPlanV1,
            GenerationPartSetV1,
            PublicationRecoveryV1,
            PublicationSaveAttemptSidecarV1,
        ),
        Box<dyn std::error::Error>,
    > {
        let current = runtime_parts();
        let set = GenerationPartSetV1::new(GenerationId::parse("0000000007")?, current.clone())?;
        let previous = GenerationPartSetV1::new(GenerationId::parse("0000000006")?, current)?;
        let recovery = PublicationRecoveryV1::new(
            "{\"recovery_schema_version\":1,\"payload\":\"exact\"}".into(),
        )?;
        let sidecar = valid_sidecar()?;
        let required_root = decode_root(ROOT_JSON.trim_end_matches(['\r', '\n']))?;
        let root = RootEnvelope::draft(
            required_root.root_schema_version(),
            5,
            1,
            1,
            12,
            required_root.metadata().clone(),
            Some(set.build_manifest("save-attempt-7".to_owned())?),
            Some(previous.build_manifest("save-attempt-6".to_owned())?),
            Some(RecoveryRef::create(
                recovery.schema_version(),
                recovery.sha256_utf8().to_owned(),
            )?),
            None,
        )?
        .bind_root_commit_id()?;
        Ok((
            GenerationRootPublicationPlanV1::new_with_auxiliary(
                &set,
                &root,
                Some(&recovery),
                Some(&sidecar),
            )?,
            previous,
            recovery,
            sidecar,
        ))
    }

    fn runtime_parts() -> BTreeMap<GenerationDomain, String> {
        BTreeMap::from([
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
        ])
    }

    fn valid_sidecar() -> Result<PublicationSaveAttemptSidecarV1, Box<dyn std::error::Error>> {
        let record = decode_save_attempt_recovery(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        Ok(PublicationSaveAttemptSidecarV1::from_record(&record)?)
    }
}
