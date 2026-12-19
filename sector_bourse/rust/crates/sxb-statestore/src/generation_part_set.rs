//! 与单一 generation 绑定的完整六域运行时载荷集合。
//!
//! 运行时发布必须同时提供 MARKET、ACCOUNTS、COMPANIES、CORPORATE、HISTORY 和 JOURNAL。
//! 本模块保留精确载荷文本，按 UTF-16 code-unit 数量和 UTF-8 字节数生成 part 描述符及清单；它不解析或
//! 重新解释各域业务 schema。
//!
//! 本模块只做内存身份和组合，不写物理键、不选择活动 generation、不发布根、不访问 JNI。
//! 域载荷语义仍由对应 owner 校验，物理写入器必须执行根最后写入和恢复栅栏。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::manifest::{parse_generation_part_key, GenerationManifest, PartDescriptor};
use super::placeholder::GenerationDomain;
use super::{error, StateStoreError, StateStoreErrorCode};
use std::collections::BTreeMap;
use sxb_types::GenerationId;

const RUNTIME_DOMAINS: [GenerationDomain; 6] = [
    GenerationDomain::Accounts,
    GenerationDomain::Companies,
    GenerationDomain::Corporate,
    GenerationDomain::History,
    GenerationDomain::Journal,
    GenerationDomain::Market,
];

/// 不可变六域载荷 set 用于一个完整运行时代。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GenerationPartSetV1 {
    generation_id: GenerationId,
    parts: BTreeMap<GenerationDomain, String>,
    descriptors: BTreeMap<GenerationDomain, PartDescriptor>,
}

impl GenerationPartSetV1 {
    /// 创建一个完整运行时代载荷 set。
    ///
    /// # 错误
    ///
    /// 返回无效-组件错误当 任意的 六个运行时域 是缺失或 当
    /// 描述符不可为 派生从 精确载荷文本。
    pub fn new(
        generation_id: GenerationId,
        parts: BTreeMap<GenerationDomain, String>,
    ) -> Result<Self, StateStoreError> {
        for domain in RUNTIME_DOMAINS {
            if !parts.contains_key(&domain) {
                return Err(error(
                    StateStoreErrorCode::InvalidComponent,
                    format!(
                        "runtime generation domain is missing: {}",
                        domain.key_suffix()
                    ),
                ));
            }
        }
        if parts.len() != RUNTIME_DOMAINS.len() {
            return Err(error(
                StateStoreErrorCode::InvalidComponent,
                "runtime generation contains an unknown or extra domain",
            ));
        }

        let mut descriptors = BTreeMap::new();
        for domain in RUNTIME_DOMAINS {
            let text = parts.get(&domain).ok_or_else(|| {
                error(
                    StateStoreErrorCode::InvalidComponent,
                    format!(
                        "runtime generation domain is missing: {}",
                        domain.key_suffix()
                    ),
                )
            })?;
            descriptors.insert(
                domain,
                PartDescriptor::describe(generation_id, domain, text)?,
            );
        }
        Ok(Self {
            generation_id,
            parts,
            descriptors,
        })
    }

    /// 从精确物理键与载荷配对构建完整运行时 generation。
    ///
    /// # 错误
    ///
    /// 缺失或多余域、格式错误或非规范键、键绑定到其他 generation，或描述符派生失败时返回错误。
    pub fn from_physical_parts(
        generation_id: GenerationId,
        physical_parts: BTreeMap<String, String>,
    ) -> Result<Self, StateStoreError> {
        if physical_parts.len() != RUNTIME_DOMAINS.len() {
            return Err(error(
                StateStoreErrorCode::InvalidComponent,
                "runtime generation must contain exactly six physical parts",
            ));
        }
        let mut parts = BTreeMap::new();
        for (key, payload) in physical_parts {
            let (part_generation, domain) = parse_generation_part_key(&key)?;
            if part_generation != generation_id {
                return Err(error(
                    StateStoreErrorCode::InvalidIdentity,
                    "physical part generation differs from expected generation",
                ));
            }
            parts.insert(domain, payload);
        }
        Self::new(generation_id, parts)
    }

    /// 返回代身份共享由每个 part。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回精确六域载荷 map。
    #[must_use]
    pub const fn parts(&self) -> &BTreeMap<GenerationDomain, String> {
        &self.parts
    }

    /// 返回一个精确域 载荷当 存在。
    #[must_use]
    pub fn part(&self, domain: GenerationDomain) -> Option<&str> {
        self.parts.get(&domain).map(String::as_str)
    }

    /// 返回派生描述符 map 使用由现有清单类型。
    #[must_use]
    pub const fn descriptors(&self) -> &BTreeMap<GenerationDomain, PartDescriptor> {
        &self.descriptors
    }

    /// 返回一个派生规范 part 描述符。
    #[must_use]
    pub fn descriptor(&self, domain: GenerationDomain) -> Option<&PartDescriptor> {
        self.descriptors.get(&domain)
    }

    /// 构建规范清单用于 these 精确六个载荷。
    pub fn build_manifest(
        &self,
        save_attempt_id: String,
    ) -> Result<GenerationManifest, StateStoreError> {
        GenerationManifest::build(
            self.generation_id,
            save_attempt_id,
            self.descriptors.clone(),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::encode_manifest;
    use std::collections::HashMap;

    const VALUES: &str =
        include_str!("../../../fixtures/statestore/generation-manifest-v1.properties");
    const ALL_SIX_JSON: &str =
        include_str!("../../../fixtures/statestore/generation-manifest-all-six-v1.json");

    #[test]
    fn six_domain_set_matches_java_manifest_and_descriptors(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let values = parse_values(VALUES);
        let generation = GenerationId::parse("0000000007")?;
        let set = GenerationPartSetV1::new(generation, runtime_parts()?)?;
        let manifest = set.build_manifest("save-attempt-7".to_owned())?;

        assert_eq!(
            manifest.manifest_sha256(),
            required(&values, "AllSixManifestSha256")?
        );
        assert_eq!(
            encode_manifest(&manifest),
            ALL_SIX_JSON.trim_end_matches(['\r', '\n'])
        );
        let companies = set
            .descriptor(GenerationDomain::Companies)
            .ok_or("missing companies descriptor")?;
        assert_eq!(
            companies.sha256_utf8(),
            required(&values, "CompaniesSha256")?
        );
        assert_eq!(
            companies.java_chars().to_string(),
            required(&values, "CompaniesJavaChars")?
        );
        assert_eq!(
            companies.utf8_bytes().to_string(),
            required(&values, "CompaniesUtf8Bytes")?
        );
        assert_eq!(companies.key(), required(&values, "CompaniesKey")?);
        Ok(())
    }

    #[test]
    fn rejects_missing_history_even_though_manifest_history_is_optional(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut parts = runtime_parts()?;
        parts.remove(&GenerationDomain::History);
        let failure = match GenerationPartSetV1::new(GenerationId::parse("0000000007")?, parts) {
            Ok(_) => return Err("missing HISTORY must not form a runtime part set".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), StateStoreErrorCode::InvalidComponent);
        Ok(())
    }

    #[test]
    fn physical_parts_require_exact_generation_keys_and_six_domains(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let generation = GenerationId::parse("0000000007")?;
        let parts = runtime_parts()?;
        let physical = parts
            .iter()
            .map(|(domain, payload)| (domain.key(generation), payload.clone()))
            .collect::<BTreeMap<_, _>>();
        let from_physical = GenerationPartSetV1::from_physical_parts(generation, physical.clone())?;
        assert_eq!(from_physical, GenerationPartSetV1::new(generation, parts)?);

        let mut wrong_generation = physical.clone();
        let companies_payload = wrong_generation
            .remove(&GenerationDomain::Companies.key(generation))
            .ok_or("missing companies physical part")?;
        wrong_generation.insert(
            "sector_bourse.gen.0000000008.companies".to_owned(),
            companies_payload,
        );
        assert_eq!(
            GenerationPartSetV1::from_physical_parts(generation, wrong_generation)
                .map_err(|failure| failure.code()),
            Err(StateStoreErrorCode::InvalidIdentity)
        );

        let mut missing = physical.clone();
        missing.remove(&GenerationDomain::History.key(generation));
        assert_eq!(
            GenerationPartSetV1::from_physical_parts(generation, missing)
                .map_err(|failure| failure.code()),
            Err(StateStoreErrorCode::InvalidComponent)
        );

        let mut malformed = physical.clone();
        let accounts_payload = malformed
            .remove(&GenerationDomain::Accounts.key(generation))
            .ok_or("missing accounts physical part")?;
        malformed.insert(
            "sector_bourse.gen.0000000007.unknown".to_owned(),
            accounts_payload,
        );
        assert_eq!(
            GenerationPartSetV1::from_physical_parts(generation, malformed)
                .map_err(|failure| failure.code()),
            Err(StateStoreErrorCode::InvalidIdentity)
        );

        let mut extra = physical;
        extra.insert(
            "sector_bourse.gen.0000000007.unknown".to_owned(),
            "{}".to_owned(),
        );
        assert_eq!(
            GenerationPartSetV1::from_physical_parts(generation, extra)
                .map_err(|failure| failure.code()),
            Err(StateStoreErrorCode::InvalidComponent)
        );
        Ok(())
    }

    fn runtime_parts() -> Result<BTreeMap<GenerationDomain, String>, Box<dyn std::error::Error>> {
        Ok(BTreeMap::from([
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
        ]))
    }

    fn parse_values(source: &str) -> HashMap<String, String> {
        source
            .lines()
            .filter_map(|line| line.split_once('='))
            .map(|(key, value)| (key.to_owned(), value.to_owned()))
            .collect()
    }

    fn required<'a>(
        values: &'a HashMap<String, String>,
        key: &str,
    ) -> Result<&'a str, Box<dyn std::error::Error>> {
        values
            .get(key)
            .map(String::as_str)
            .ok_or_else(|| format!("missing fixture key: {key}").into())
    }
}
