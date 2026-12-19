//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/importer.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   编排旧六域输入的键识别、根与 manifest 闭包、声明长度/哈希核对、版本解析和不可变预览。
//!
//! 边界与不变量：
//!   不读取外部存储、不写任何状态；任何缺域、重复、未知、控制字符、截断或哈希不一致都会阻断导入。
//!
//! 已知风险：
//!   预览只表示第一段核心具备继续显式确认的资格，不包含新格式写入、重载或生产接线。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use crate::diagnostics::{Diagnostics, ParserIssue};
use crate::domain::parse_domain;
use crate::encoding::{contains_control, is_generation_id, is_visible_ascii};
use crate::model::{
    LegacyDomain, LegacyDomainSummary, LegacyEvidence, LegacyImportPreview, LegacyIssueCode,
    LegacySnapshotInput, LegacyVersions, ROOT_KEY,
};
use crate::root::{parse_root, GenerationManifest, ParsedRoot};
use std::collections::{BTreeMap, BTreeSet};

const GENERATION_PREFIX: &str = "sector_bourse.gen.";

#[derive(Clone, Debug)]
struct Candidate {
    key: String,
    generation_id: String,
    entry_index: usize,
}

#[derive(Clone, Debug)]
enum ParsedKeyKind {
    Root,
    Generation {
        generation_id: String,
        suffix: String,
    },
    Other,
}

#[derive(Clone, Debug)]
struct ParsedKey {
    index: usize,
    key: String,
    kind: ParsedKeyKind,
}

/// 对旧六域原始输入生成只读预检；输入 bytes 不被修改，结果不携带写入能力。
#[must_use]
pub fn preview(input: &LegacySnapshotInput) -> LegacyImportPreview {
    let evidence = LegacyEvidence::capture(input.entries());
    let mut diagnostics = Diagnostics::default();
    let mut versions = LegacyVersions::default();
    let mut root_index = None;
    let mut candidates: BTreeMap<LegacyDomain, Candidate> = BTreeMap::new();
    let mut blocked_domains = BTreeSet::new();
    let mut seen_keys = BTreeSet::new();
    let mut parsed_keys = Vec::new();
    let mut duplicate_keys = Vec::new();

    for (index, entry) in input.entries().iter().enumerate() {
        let key_bytes = entry.key_bytes();
        let key = match std::str::from_utf8(key_bytes) {
            Ok(value) => value,
            Err(_) => {
                diagnostics.push(ParserIssue::rejection(
                    LegacyIssueCode::InvalidUtf8,
                    format!("$.entries[{index}].key"),
                    "存储键不是合法 UTF-8。",
                ));
                continue;
            }
        };
        if contains_control(key) {
            diagnostics.push(ParserIssue::rejection(
                LegacyIssueCode::ControlCharacter,
                format!("$.entries[{index}].key"),
                "存储键包含控制字符。",
            ));
            continue;
        }
        if key.is_empty() || !is_visible_ascii(key) {
            diagnostics.push(ParserIssue::rejection(
                LegacyIssueCode::InvalidStorageKey,
                format!("$.entries[{index}].key"),
                "存储键必须是非空可见 ASCII 且不含空格。",
            ));
            continue;
        }
        if !seen_keys.insert(key.to_owned()) {
            duplicate_keys.push((key.to_owned(), index));
            diagnostics.push(ParserIssue::conflict(
                LegacyIssueCode::DuplicateStorageKey,
                format!("$.entries[{index}].key"),
                format!("输入包含重复物理键 {key}。"),
            ));
            continue;
        }
        if key == ROOT_KEY {
            root_index = Some(index);
            parsed_keys.push(ParsedKey {
                index,
                key: key.to_owned(),
                kind: ParsedKeyKind::Root,
            });
            continue;
        }
        let Some(remainder) = key.strip_prefix(GENERATION_PREFIX) else {
            parsed_keys.push(ParsedKey {
                index,
                key: key.to_owned(),
                kind: ParsedKeyKind::Other,
            });
            continue;
        };
        let Some((generation_id, suffix)) = remainder.rsplit_once('.') else {
            diagnostics.push(ParserIssue::rejection(
                LegacyIssueCode::InvalidStorageKey,
                format!("$.entries[{index}].key"),
                format!("generation 域键 {key} 缺少 generation 或域后缀。"),
            ));
            continue;
        };
        if !is_generation_id(generation_id) {
            diagnostics.push(ParserIssue::rejection(
                LegacyIssueCode::InvalidStorageKey,
                format!("$.entries[{index}].key"),
                format!("generation 域键 {key} 的 generation 不是 10 位数字。"),
            ));
            continue;
        }
        parsed_keys.push(ParsedKey {
            index,
            key: key.to_owned(),
            kind: ParsedKeyKind::Generation {
                generation_id: generation_id.to_owned(),
                suffix: suffix.to_owned(),
            },
        });
    }

    let root = parse_root_entry(root_index, &evidence, &mut diagnostics, &mut versions);
    let (active_generation, manifest) = match &root {
        Some(root) => {
            let active = root.active_generation.as_ref();
            (active.map(|value| value.generation_id.clone()), active)
        }
        None => (None, None),
    };

    for (duplicate_key, duplicate_index) in duplicate_keys {
        for domain in LegacyDomain::PHYSICAL_ORDER {
            if active_generation
                .as_deref()
                .is_some_and(|active| duplicate_key == domain.key(active))
            {
                blocked_domains.insert(domain);
                diagnostics.push(ParserIssue::conflict(
                    LegacyIssueCode::DuplicateDomain,
                    format!("$.entries[{duplicate_index}].key"),
                    format!(
                        "域 {} 在活动 generation 中出现重复物理条目。",
                        domain.key_suffix()
                    ),
                ));
            }
        }
    }

    for parsed in parsed_keys {
        match parsed.kind {
            ParsedKeyKind::Root => {}
            ParsedKeyKind::Other => {
                diagnostics.push(ParserIssue::out_of_scope(
                    format!("$.entries[{}].key", parsed.index),
                    format!(
                        "键 {} 不在根加活动 generation 六域范围内，已完整保留在源 bytes 证据中。",
                        parsed.key
                    ),
                ));
            }
            ParsedKeyKind::Generation {
                generation_id,
                suffix,
            } => {
                let Some(domain) = LegacyDomain::from_suffix(&suffix) else {
                    diagnostics.push(ParserIssue::rejection(
                        LegacyIssueCode::UnknownDomain,
                        format!("$.entries[{}].key", parsed.index),
                        format!("generation 域键 {} 使用未知域后缀 {suffix}。", parsed.key),
                    ));
                    continue;
                };
                if active_generation.as_deref() != Some(generation_id.as_str()) {
                    diagnostics.push(ParserIssue::out_of_scope(
                        format!("$.entries[{}].key", parsed.index),
                        format!(
                            "generation 域键 {} 不属于活动 generation {}，已完整保留在源 bytes 证据中。",
                            parsed.key,
                            active_generation.as_deref().unwrap_or("UNKNOWN")
                        ),
                    ));
                    continue;
                }
                if candidates.contains_key(&domain) {
                    blocked_domains.insert(domain);
                    diagnostics.push(ParserIssue::conflict(
                        LegacyIssueCode::DuplicateDomain,
                        format!("$.entries[{}].key", parsed.index),
                        format!(
                            "域 {} 在活动 generation 中出现多个物理条目。",
                            domain.key_suffix()
                        ),
                    ));
                    continue;
                }
                candidates.insert(
                    domain,
                    Candidate {
                        key: parsed.key,
                        generation_id,
                        entry_index: parsed.index,
                    },
                );
            }
        }
    }

    if let Some(manifest) = manifest {
        validate_manifest_binding(
            manifest,
            &mut candidates,
            &mut blocked_domains,
            &mut diagnostics,
        );
    }

    let mut summaries = Vec::with_capacity(6);
    let mut parsed_facts = Vec::new();
    for domain in LegacyDomain::PHYSICAL_ORDER {
        let candidate = candidates.get(&domain);
        let descriptor = manifest.and_then(|manifest| manifest.parts.get(&domain));
        let declared_sha = descriptor.map(|value| value.sha256_utf8.clone());
        let declared_bytes = descriptor.map(|value| value.utf8_bytes);
        let declared_chars = descriptor.map(|value| value.java_chars);
        let Some(candidate) = candidate else {
            let expected_key = active_generation
                .as_ref()
                .map(|generation| domain.key(generation));
            summaries.push(
                LegacyDomainSummary::missing(domain, expected_key).with_declaration(
                    declared_sha,
                    declared_bytes,
                    declared_chars,
                ),
            );
            diagnostics.push(ParserIssue::missing(
                LegacyIssueCode::MissingDomain,
                format!("$.domains.{}", domain.key_suffix()),
                format!("缺少活动 generation 的 {} 域。", domain.key_suffix()),
            ));
            continue;
        };

        let record = &evidence.entries()[candidate.entry_index];
        let mut accepted = !blocked_domains.contains(&domain);
        if let Some(active) = &active_generation {
            if candidate.generation_id != *active {
                accepted = false;
            }
        }
        if let Some(manifest) = manifest {
            match manifest.parts.get(&domain) {
                Some(part) => {
                    if part.sha256_utf8 != *record.value_sha256() {
                        diagnostics.push(ParserIssue::rejection(
                            LegacyIssueCode::DeclaredHashMismatch,
                            format!(
                                "$.active_generation.parts.{}.sha256_utf8",
                                domain.key_suffix()
                            ),
                            format!(
                                "{} 域实际 SHA-256 {} 与 manifest 声明 {} 不一致。",
                                domain.key_suffix(),
                                record.value_sha256(),
                                part.sha256_utf8
                            ),
                        ));
                        accepted = false;
                    }
                    if part.utf8_bytes != record.utf8_bytes() {
                        diagnostics.push(ParserIssue::rejection(
                            LegacyIssueCode::DeclaredLengthMismatch,
                            format!(
                                "$.active_generation.parts.{}.utf8_bytes",
                                domain.key_suffix()
                            ),
                            format!(
                                "{} 域实际 UTF-8 bytes {} 与 manifest 声明 {} 不一致。",
                                domain.key_suffix(),
                                record.utf8_bytes(),
                                part.utf8_bytes
                            ),
                        ));
                        accepted = false;
                    }
                    if record.java_chars() != Some(part.java_chars) {
                        diagnostics.push(ParserIssue::rejection(
                            LegacyIssueCode::DeclaredLengthMismatch,
                            format!(
                                "$.active_generation.parts.{}.java_chars",
                                domain.key_suffix()
                            ),
                            format!(
                                "{} 域实际 UTF-16 chars 与 manifest 声明 {} 不一致。",
                                domain.key_suffix(),
                                part.java_chars
                            ),
                        ));
                        accepted = false;
                    }
                }
                None if candidate.generation_id == active_generation.as_deref().unwrap_or("") => {
                    diagnostics.push(ParserIssue::conflict(
                        LegacyIssueCode::ManifestConflict,
                        format!("$.domains.{}", domain.key_suffix()),
                        format!(
                            "输入包含 {} 域，但活动 manifest 未声明该 part。",
                            domain.key_suffix()
                        ),
                    ));
                    accepted = false;
                }
                None => {}
            }
        }

        let source_text = std::str::from_utf8(record.value_bytes());
        let (version, mut domain_outcome) = match source_text {
            Ok(text) => {
                let source_path = format!("$.domains.{}", domain.key_suffix());
                let outcome = parse_domain(domain, text, &source_path);
                (outcome.version, Some(outcome))
            }
            Err(_) => {
                diagnostics.push(ParserIssue::rejection(
                    LegacyIssueCode::InvalidUtf8,
                    format!("$.domains.{}.bytes", domain.key_suffix()),
                    format!("{} 域 bytes 不是合法 UTF-8。", domain.key_suffix()),
                ));
                (None, None)
            }
        };
        if let Some(outcome) = domain_outcome.as_mut() {
            versions.set_domain_encoding(domain, outcome.version);
            if domain == LegacyDomain::History {
                versions.set_history_kind(outcome.history_kind);
            }
            if !outcome.accepted() {
                accepted = false;
                diagnostics.extend(std::mem::take(&mut outcome.issues));
            }
            parsed_facts.push((domain, outcome.facts.clone()));
        }
        summaries.push(LegacyDomainSummary::observed(
            domain,
            candidate.key.clone(),
            record.value_sha256().to_owned(),
            record.utf8_bytes(),
            record.java_chars(),
            declared_sha,
            declared_bytes,
            declared_chars,
            version,
            accepted,
        ));
    }

    validate_cross_domain(
        root.as_ref(),
        active_generation.as_deref(),
        &parsed_facts,
        &mut diagnostics,
    );

    let (missing, conflicts, rejections, out_of_scope) = diagnostics.into_parts();
    LegacyImportPreview::new(
        evidence,
        versions,
        missing,
        conflicts,
        rejections,
        out_of_scope,
        summaries,
    )
}

fn parse_root_entry(
    root_index: Option<usize>,
    evidence: &LegacyEvidence,
    diagnostics: &mut Diagnostics,
    versions: &mut LegacyVersions,
) -> Option<ParsedRoot> {
    let Some(index) = root_index else {
        diagnostics.push(ParserIssue::missing(
            LegacyIssueCode::MissingRoot,
            "$.root",
            "输入缺少 sector_bourse.root。",
        ));
        return None;
    };
    let record = &evidence.entries()[index];
    let Ok(source) = std::str::from_utf8(record.value_bytes()) else {
        diagnostics.push(ParserIssue::rejection(
            LegacyIssueCode::InvalidUtf8,
            "$.root.bytes",
            "root 原始 bytes 不是合法 UTF-8。",
        ));
        return None;
    };
    let outcome = parse_root(source);
    versions.set_root(outcome.root_schema_version, outcome.state_schema_version);
    diagnostics.extend(outcome.issues);
    outcome.root
}

fn validate_manifest_binding(
    manifest: &GenerationManifest,
    candidates: &mut BTreeMap<LegacyDomain, Candidate>,
    blocked_domains: &mut BTreeSet<LegacyDomain>,
    diagnostics: &mut Diagnostics,
) {
    for (domain, candidate) in candidates.iter() {
        if candidate.generation_id != manifest.generation_id {
            blocked_domains.insert(*domain);
            diagnostics.push(ParserIssue::conflict(
                LegacyIssueCode::GenerationMismatch,
                format!("$.domains.{}", domain.key_suffix()),
                format!(
                    "{} 域键 generation {} 与活动 generation {} 不一致。",
                    domain.key_suffix(),
                    candidate.generation_id,
                    manifest.generation_id
                ),
            ));
            continue;
        }
        if !manifest.parts.contains_key(domain) {
            blocked_domains.insert(*domain);
            diagnostics.push(ParserIssue::conflict(
                LegacyIssueCode::ManifestConflict,
                format!("$.domains.{}", domain.key_suffix()),
                format!(
                    "输入包含 {} 域，但活动 manifest 未声明该 part。",
                    domain.key_suffix()
                ),
            ));
        }
    }
    for domain in LegacyDomain::MANIFEST_ORDER {
        if !manifest.parts.contains_key(&domain) {
            blocked_domains.insert(domain);
            diagnostics.push(ParserIssue::missing(
                LegacyIssueCode::MissingDomain,
                format!("$.active_generation.parts.{}", domain.key_suffix()),
                format!(
                    "活动 manifest 缺少 {} 域，运行时恢复不能静默补空域。",
                    domain.key_suffix()
                ),
            ));
        }
    }
}

fn validate_cross_domain(
    root: Option<&ParsedRoot>,
    active_generation: Option<&str>,
    facts: &[(LegacyDomain, crate::domain::DomainFacts)],
    diagnostics: &mut Diagnostics,
) {
    let root_opening = root.and_then(ParsedRoot::opening_basis_id);
    for (domain, value) in facts {
        match domain {
            LegacyDomain::Accounts => {
                if let (Some(active), Some(observed)) =
                    (active_generation, value.accounts_generation_id.as_deref())
                {
                    if active != observed {
                        diagnostics.push(ParserIssue::conflict(
                            LegacyIssueCode::GenerationMismatch,
                            "$.domains.accounts.runtime_identity.generation_id",
                            format!(
                                "ACCOUNTS generation_id {observed} 与活动 generation {active} 冲突。"
                            ),
                        ));
                    }
                }
            }
            LegacyDomain::Journal => {
                if let (Some(expected), Some(observed)) =
                    (root_opening, value.journal_opening_basis_id.as_deref())
                {
                    if expected != observed {
                        diagnostics.push(ParserIssue::conflict(
                            LegacyIssueCode::CrossDomainConflict,
                            "$.domains.journal.opening_balance.opening_basis_id",
                            format!(
                                "JOURNAL opening_basis_id {observed} 与根 opening_basis_id {expected} 冲突。"
                            ),
                        ));
                    }
                }
            }
            _ => {}
        }
    }
}
