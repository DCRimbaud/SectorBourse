//! generation part 描述符和清单身份。
//!
//! 描述符记录规范键、精确 UTF-8 SHA-256、UTF-16 code-unit 数量、UTF-8 字节数和必需域标记；清单
//! 按固定域顺序组合这些描述符并派生自身哈希。解码拒绝非规范键、重复域、哈希篡改或缺失必需域。
//!
//! 本模块只做身份、校验和哈希，不写物理键、不读取存档、不发布 generation。根 envelope 与活动/
//! 前一代物理发布仍由外层模块负责。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::placeholder::GenerationDomain;
use super::{error, lower_hex, StateStoreError, StateStoreErrorCode};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use sxb_types::GenerationId;

const SHA256_PREFIX: &str = "sha256:";
const SHA256_TEXT_LENGTH: usize = 71;
pub(crate) const ZERO_SHA256: &str =
    "sha256:0000000000000000000000000000000000000000000000000000000000000000";
const GENERATION_KEY_PREFIX: &str = "sector_bourse.gen.";
const MANIFEST_ORDER: [GenerationDomain; 6] = [
    GenerationDomain::Accounts,
    GenerationDomain::Companies,
    GenerationDomain::Corporate,
    GenerationDomain::History,
    GenerationDomain::Journal,
    GenerationDomain::Market,
];

/// 不可变描述符用于一个精确持久化代 part。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PartDescriptor {
    key: String,
    sha256_utf8: String,
    java_chars: u64,
    utf8_bytes: u64,
    required: bool,
}

impl PartDescriptor {
    /// 创建一个已校验描述符从 精确持久化文本。
    pub fn describe(
        generation_id: GenerationId,
        domain: GenerationDomain,
        text: &str,
    ) -> Result<Self, StateStoreError> {
        let key = domain.key(generation_id);
        let utf8_bytes = u64::try_from(text.len()).map_err(|_| {
            error(
                StateStoreErrorCode::InvalidField,
                "UTF-8 byte count overflow",
            )
        })?;
        let java_chars = u64::try_from(text.encode_utf16().count()).map_err(|_| {
            error(
                StateStoreErrorCode::InvalidField,
                "Java char count overflow",
            )
        })?;
        Ok(Self {
            key,
            sha256_utf8: hash_text(text),
            java_chars,
            utf8_bytes,
            required: domain.is_required(),
        })
    }

    /// 创建一个描述符从已经 measured 字段。
    pub fn new(
        key: String,
        sha256_utf8: String,
        java_chars: u64,
        utf8_bytes: u64,
        required: bool,
    ) -> Result<Self, StateStoreError> {
        Ok(Self {
            key: require_generation_key(key)?,
            sha256_utf8: require_sha256(sha256_utf8, "sha256Utf8")?,
            java_chars,
            utf8_bytes,
            required,
        })
    }

    /// 返回精确 generation-domain 键。
    #[must_use]
    pub fn key(&self) -> &str {
        &self.key
    }

    /// 返回 prefixed SHA-256 的精确 UTF-8 字节。
    #[must_use]
    pub fn sha256_utf8(&self) -> &str {
        &self.sha256_utf8
    }

    /// 返回 UTF-16 code-unit 数量。
    #[must_use]
    pub const fn java_chars(&self) -> u64 {
        self.java_chars
    }

    /// 返回 UTF-8 字节数量。
    #[must_use]
    pub const fn utf8_bytes(&self) -> u64 {
        self.utf8_bytes
    }

    /// 判断所属域是 mandatory。
    #[must_use]
    pub const fn required(&self) -> bool {
        self.required
    }
}

/// 不可变清单用于一个代且其精确 declared 部分。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GenerationManifest {
    generation_id: GenerationId,
    save_attempt_id: String,
    manifest_sha256: String,
    parts: BTreeMap<GenerationDomain, PartDescriptor>,
}

impl GenerationManifest {
    /// 构建一个清单且 派生其 规范清单哈希。
    pub fn build(
        generation_id: GenerationId,
        save_attempt_id: String,
        parts: BTreeMap<GenerationDomain, PartDescriptor>,
    ) -> Result<Self, StateStoreError> {
        let draft = Self::new(
            generation_id,
            save_attempt_id,
            ZERO_SHA256.to_owned(),
            parts,
        )?;
        let manifest_sha256 = hash_parts(&draft.parts)?;
        draft.with_manifest_sha256(manifest_sha256)
    }

    /// 创建一个清单带有显式规范哈希。
    pub fn new(
        generation_id: GenerationId,
        save_attempt_id: String,
        manifest_sha256: String,
        parts: BTreeMap<GenerationDomain, PartDescriptor>,
    ) -> Result<Self, StateStoreError> {
        let save_attempt_id = require_identifier(save_attempt_id, "saveAttemptId")?;
        let manifest_sha256 = require_sha256(manifest_sha256, "manifestSha256")?;
        for (domain, descriptor) in &parts {
            if descriptor.required() != domain.is_required() {
                return Err(error(
                    StateStoreErrorCode::InvalidComponent,
                    "part required flag differs from domain rule",
                ));
            }
            if descriptor.key() != domain.key(generation_id) {
                return Err(error(
                    StateStoreErrorCode::InvalidIdentity,
                    "part key does not match generation and domain",
                ));
            }
        }
        for domain in MANIFEST_ORDER {
            if domain.is_required() && !parts.contains_key(&domain) {
                return Err(error(
                    StateStoreErrorCode::InvalidComponent,
                    format!("required domain is missing: {}", domain.key_suffix()),
                ));
            }
        }
        Ok(Self {
            generation_id,
            save_attempt_id,
            manifest_sha256,
            parts,
        })
    }

    /// 返回代身份。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回保存尝试身份。
    #[must_use]
    pub fn save_attempt_id(&self) -> &str {
        &self.save_attempt_id
    }

    /// 返回规范清单哈希。
    #[must_use]
    pub fn manifest_sha256(&self) -> &str {
        &self.manifest_sha256
    }

    /// 返回全部域 descriptors 在规范 map 订单。
    #[must_use]
    pub const fn parts(&self) -> &BTreeMap<GenerationDomain, PartDescriptor> {
        &self.parts
    }

    /// 返回一个可选域 描述符。
    #[must_use]
    pub fn part(&self, domain: GenerationDomain) -> Option<&PartDescriptor> {
        self.parts.get(&domain)
    }

    /// 返回清单 rebound 到新规范哈希。
    pub fn with_manifest_sha256(&self, manifest_sha256: String) -> Result<Self, StateStoreError> {
        Self::new(
            self.generation_id,
            self.save_attempt_id.clone(),
            manifest_sha256,
            self.parts.clone(),
        )
    }

    /// 重新计算清单哈希从当前 descriptors。
    pub fn recompute_manifest_sha256(&self) -> Result<String, StateStoreError> {
        hash_parts(&self.parts)
    }
}

/// 编码一个清单为精确规范 JSON 对象。
pub fn encode_manifest(manifest: &GenerationManifest) -> String {
    let mut json = String::new();
    json.push('{');
    append_json_string(&mut json, "generation_id");
    json.push(':');
    append_json_string(&mut json, &manifest.generation_id.to_string());
    json.push(',');
    append_json_string(&mut json, "save_attempt_id");
    json.push(':');
    append_json_string(&mut json, &manifest.save_attempt_id);
    json.push(',');
    append_json_string(&mut json, "manifest_sha256");
    json.push(':');
    append_json_string(&mut json, &manifest.manifest_sha256);
    json.push(',');
    append_json_string(&mut json, "parts");
    json.push(':');
    json.push_str(&parts_json(&manifest.parts));
    json.push('}');
    json
}

/// 解码且验证一个精确规范清单 JSON 文档。
pub fn decode_manifest(source: &str) -> Result<GenerationManifest, StateStoreError> {
    let document: ManifestDto = serde_json::from_str(source).map_err(|failure| {
        error(
            StateStoreErrorCode::InvalidJson,
            format!("manifest JSON decoding failed: {failure}"),
        )
    })?;
    let generation_id = GenerationId::parse(&document.generation_id).map_err(|_| {
        error(
            StateStoreErrorCode::InvalidIdentity,
            "invalid manifest generation",
        )
    })?;
    let mut parts = BTreeMap::new();
    for (domain_text, dto) in document.parts {
        let domain = GenerationDomain::from_key_suffix(&domain_text).ok_or_else(|| {
            error(
                StateStoreErrorCode::InvalidIdentity,
                "manifest contains an unknown generation domain",
            )
        })?;
        let descriptor = PartDescriptor::new(
            dto.key,
            dto.sha256_utf8,
            dto.java_chars,
            dto.utf8_bytes,
            dto.required,
        )?;
        if parts.insert(domain, descriptor).is_some() {
            return Err(error(
                StateStoreErrorCode::InvalidComponent,
                "manifest contains a duplicate generation domain",
            ));
        }
    }
    let manifest = GenerationManifest::new(
        generation_id,
        document.save_attempt_id,
        document.manifest_sha256,
        parts,
    )?;
    if manifest.recompute_manifest_sha256()? != manifest.manifest_sha256()
        || encode_manifest(&manifest) != source
    {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            "manifest hash or canonical JSON mismatch",
        ));
    }
    Ok(manifest)
}

fn hash_parts(
    parts: &BTreeMap<GenerationDomain, PartDescriptor>,
) -> Result<String, StateStoreError> {
    Ok(hash_text(&parts_json(parts)))
}

fn parts_json(parts: &BTreeMap<GenerationDomain, PartDescriptor>) -> String {
    let mut json = String::from("{");
    let mut first = true;
    for domain in MANIFEST_ORDER {
        let Some(part) = parts.get(&domain) else {
            continue;
        };
        if !first {
            json.push(',');
        }
        json.push('"');
        json.push_str(domain.key_suffix());
        json.push_str("\":{");
        json.push_str("\"key\":\"");
        json.push_str(part.key());
        json.push_str("\",\"sha256_utf8\":\"");
        json.push_str(part.sha256_utf8());
        json.push_str("\",\"java_chars\":");
        json.push_str(&part.java_chars().to_string());
        json.push_str(",\"utf8_bytes\":");
        json.push_str(&part.utf8_bytes().to_string());
        json.push_str(",\"required\":");
        json.push_str(if part.required() { "true" } else { "false" });
        json.push('}');
        first = false;
    }
    json.push('}');
    json
}

pub(crate) fn hash_text(text: &str) -> String {
    format!(
        "{SHA256_PREFIX}{}",
        lower_hex(Sha256::digest(text.as_bytes()))
    )
}

pub(crate) fn append_json_string(json: &mut String, value: &str) {
    json.push('"');
    for character in value.chars() {
        match character {
            '"' => json.push_str("\\\""),
            '\\' => json.push_str("\\\\"),
            '\u{08}' => json.push_str("\\b"),
            '\u{0c}' => json.push_str("\\f"),
            '\n' => json.push_str("\\n"),
            '\r' => json.push_str("\\r"),
            '\t' => json.push_str("\\t"),
            '\u{00}'..='\u{1f}' => {
                json.push_str(&format!("\\u{:04x}", u32::from(character)));
            }
            _ => json.push(character),
        }
    }
    json.push('"');
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ManifestDto {
    generation_id: String,
    save_attempt_id: String,
    manifest_sha256: String,
    parts: BTreeMap<String, PartDto>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PartDto {
    key: String,
    sha256_utf8: String,
    java_chars: u64,
    utf8_bytes: u64,
    required: bool,
}

fn require_generation_key(key: String) -> Result<String, StateStoreError> {
    parse_generation_part_key(&key)?;
    Ok(key)
}

pub(crate) fn parse_generation_part_key(
    key: &str,
) -> Result<(GenerationId, GenerationDomain), StateStoreError> {
    let Some(remainder) = key.strip_prefix(GENERATION_KEY_PREFIX) else {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "part key must be a canonical generation key",
        ));
    };
    let Some((generation_text, domain_text)) = remainder.rsplit_once('.') else {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "part key must include generation and domain",
        ));
    };
    let generation = GenerationId::parse(generation_text)
        .map_err(|_| error(StateStoreErrorCode::InvalidIdentity, "invalid generation"))?;
    let Some(domain) = GenerationDomain::from_key_suffix(domain_text) else {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "unknown generation domain",
        ));
    };
    if key != domain.key(generation) {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "part key is not canonical",
        ));
    }
    Ok((generation, domain))
}

pub(crate) fn require_identifier(value: String, label: &str) -> Result<String, StateStoreError> {
    if value.is_empty() || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte)) {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            format!("{label} must contain visible ASCII without spaces"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_sha256(value: String, label: &str) -> Result<String, StateStoreError> {
    if value.len() != SHA256_TEXT_LENGTH
        || !value.starts_with(SHA256_PREFIX)
        || !value[SHA256_PREFIX.len()..]
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            format!("{label} must be sha256: followed by lower-case hex"),
        ));
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str =
        include_str!("../../../fixtures/statestore/generation-manifest-v1.properties");
    const REQUIRED_JSON: &str =
        include_str!("../../../fixtures/statestore/generation-manifest-v1.json");
    const ALL_SIX_JSON: &str =
        include_str!("../../../fixtures/statestore/generation-manifest-all-six-v1.json");

    fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn parts() -> Result<BTreeMap<GenerationDomain, PartDescriptor>, Box<dyn std::error::Error>> {
        let generation = GenerationId::parse("0000000007")?;
        let mut result = BTreeMap::new();
        for (domain, text) in [
            (GenerationDomain::Accounts, "{\"payload\":\"accounts\"}"),
            (GenerationDomain::Companies, "{\"payload\":\"公司🙂\"}"),
            (GenerationDomain::Corporate, "{\"payload\":\"corporate\"}"),
            (GenerationDomain::Journal, "{\"payload\":\"journal\"}"),
            (GenerationDomain::Market, "{\"payload\":\"market\"}"),
        ] {
            result.insert(domain, PartDescriptor::describe(generation, domain, text)?);
        }
        Ok(result)
    }

    #[test]
    fn descriptor_counts_java_utf16_and_utf8() -> Result<(), Box<dyn std::error::Error>> {
        let descriptor = PartDescriptor::describe(
            GenerationId::parse("0000000007")?,
            GenerationDomain::Companies,
            "{\"payload\":\"公司🙂\"}",
        )?;
        let expected_java_chars: u64 = value("CompaniesJavaChars")?.parse()?;
        let expected_utf8_bytes: u64 = value("CompaniesUtf8Bytes")?.parse()?;
        assert_eq!(descriptor.java_chars(), expected_java_chars);
        assert_eq!(descriptor.utf8_bytes(), expected_utf8_bytes);
        assert_eq!(descriptor.sha256_utf8(), value("CompaniesSha256")?);
        Ok(())
    }

    #[test]
    fn required_manifest_hash_matches_java() -> Result<(), Box<dyn std::error::Error>> {
        let manifest = GenerationManifest::build(
            GenerationId::parse("0000000007")?,
            "save-attempt-7".to_owned(),
            parts()?,
        )?;
        assert_eq!(manifest.manifest_sha256(), value("ManifestSha256")?);
        assert_eq!(
            manifest.recompute_manifest_sha256()?,
            value("ManifestSha256")?
        );
        Ok(())
    }

    #[test]
    fn optional_history_changes_manifest_hash() -> Result<(), Box<dyn std::error::Error>> {
        let mut all = parts()?;
        all.insert(
            GenerationDomain::History,
            PartDescriptor::describe(
                GenerationId::parse("0000000007")?,
                GenerationDomain::History,
                "{\"payload\":\"history\"}",
            )?,
        );
        let manifest = GenerationManifest::build(
            GenerationId::parse("0000000007")?,
            "save-attempt-7".to_owned(),
            all,
        )?;
        assert_eq!(manifest.manifest_sha256(), value("AllSixManifestSha256")?);
        Ok(())
    }

    #[test]
    fn required_and_all_six_json_round_trip_exactly() -> Result<(), Box<dyn std::error::Error>> {
        let required = decode_manifest(REQUIRED_JSON.trim_end_matches(['\r', '\n']))?;
        assert_eq!(required.manifest_sha256(), value("ManifestSha256")?);
        assert_eq!(
            encode_manifest(&required),
            REQUIRED_JSON.trim_end_matches(['\r', '\n'])
        );

        let all_six = decode_manifest(ALL_SIX_JSON.trim_end_matches(['\r', '\n']))?;
        assert_eq!(all_six.manifest_sha256(), value("AllSixManifestSha256")?);
        assert_eq!(
            encode_manifest(&all_six),
            ALL_SIX_JSON.trim_end_matches(['\r', '\n'])
        );
        Ok(())
    }

    #[test]
    fn manifest_json_rejects_noncanonical_whitespace() {
        assert!(decode_manifest(&format!(" {}", REQUIRED_JSON.trim_end())).is_err());
    }

    #[test]
    fn missing_required_domain_fails_closed() -> Result<(), Box<dyn std::error::Error>> {
        let mut incomplete = parts()?;
        incomplete.remove(&GenerationDomain::Market);
        assert!(GenerationManifest::build(
            GenerationId::parse("0000000007")?,
            "save-attempt-7".to_owned(),
            incomplete,
        )
        .is_err());
        Ok(())
    }
}
