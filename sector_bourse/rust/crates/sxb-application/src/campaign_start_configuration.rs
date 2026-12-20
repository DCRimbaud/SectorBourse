//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/campaign_start_configuration.rs
//! Crate：sxb-application
//!
//! 职责：
//!   校验并持有随战役冻结的开局配置，使市场节奏、每手股数、公司纳入范围和估值政策在保存恢复后保持不变。
//!
//! 边界与不变量：
//!   只接受 schemaVersion=1 的完整规范对象；所有字段必须通过范围、枚举、哈希格式和规范配置摘要校验，
//!   不读取当前设置，不补默认值，不接受未知字段。
//!
//! 失败语义：
//!   非法 JSON、缺失/未知字段、越界值、重复或未知枚举、摘要不一致全部 fail closed。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use sxb_canonical::CanonicalWriter;
use sxb_types::Price;

const CAMPAIGN_START_CONFIGURATION_SCHEMA_VERSION: u32 = 1;
const CAMPAIGN_START_CONFIGURATION_HASH_DOMAIN: &str =
    "SECTOR_BOURSE_CAMPAIGN_START_CONFIGURATION_V1";
const MAXIMUM_TICKS_PER_DAY: u32 = 4_096;
const MAXIMUM_BOARD_LOT_SIZE: i64 = 1_000_000;
const MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING: i64 = 1_000_000_000_000;
const MAXIMUM_SUPPORTED_INSTRUMENTS: u32 = 256;
const TEXT_LIMIT: usize = 96;

const SECTOR_ROLE_ORDER: [&str; 12] = [
    "PRODUCTIVE",
    "PROCESSING",
    "MANUFACTURING",
    "LOGISTICS",
    "SERVICES",
    "DEFENSE",
    "GOVERNANCE",
    "SOCIAL",
    "CAPITAL_PROJECT",
    "RESEARCH",
    "FINANCE",
    "UNCLASSIFIED",
];

const INDUSTRY_KIND_ORDER: [&str; 4] = ["INDUSTRY", "STRUCTURE", "OTHER", "UNKNOWN"];

/// 开局配置校验失败。
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CampaignStartConfigurationErrorV1 {
    diagnostic: String,
}

impl CampaignStartConfigurationErrorV1 {
    fn new(diagnostic: impl Into<String>) -> Self {
        Self {
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl std::fmt::Display for CampaignStartConfigurationErrorV1 {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl std::error::Error for CampaignStartConfigurationErrorV1 {}

/// 经过严格校验和规范化的战役开局冻结配置。
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CampaignStartConfigurationV1 {
    document: CampaignStartConfigurationDocument,
    canonical_json: String,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CampaignStartConfigurationDocument {
    schema_version: u32,
    ticks_per_day: u32,
    board_lot_size: i64,
    bootstrap_shares_outstanding_units: i64,
    bootstrap_fallback_price_raw: i64,
    multi_instrument_enabled: bool,
    maximum_instrument_count: u32,
    company_projection_policy: EconomyCompanyProjectionPolicyDocument,
    valuation_policy_version: String,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    valuation_policy_hash: String,
    configuration_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EconomyCompanyProjectionPolicyDocument {
    policy_version: String,
    eligible_roles: Vec<String>,
    eligible_kinds: Vec<String>,
    allow_player_owned: bool,
    allow_non_functional: bool,
    allow_building: bool,
    allow_upgrading: bool,
    policy_hash: String,
}

impl CampaignStartConfigurationV1 {
    /// 从严格 JSON 解码、规范化并校验开局配置。
    pub fn decode_json(source: &str) -> Result<Self, CampaignStartConfigurationErrorV1> {
        let mut document: CampaignStartConfigurationDocument = serde_json::from_str(source)
            .map_err(|failure| {
                CampaignStartConfigurationErrorV1::new(format!(
                    "campaign start configuration JSON: {failure}"
                ))
            })?;
        normalize_and_validate(&mut document)?;
        let canonical_json = serde_json::to_string(&document).map_err(|failure| {
            CampaignStartConfigurationErrorV1::new(format!(
                "campaign start configuration canonical JSON: {failure}"
            ))
        })?;
        let state_hash = sha256_hex(canonical_json.as_bytes());
        Ok(Self {
            document,
            canonical_json,
            state_hash,
        })
    }

    /// 返回规范 JSON 文本，用于 committed 快照与宿主视图。
    #[must_use]
    pub fn canonical_json(&self) -> &str {
        &self.canonical_json
    }

    /// 返回规范 JSON 字节的 SHA-256，用于 committed state hash。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回配置自身的规范摘要。
    #[must_use]
    pub fn configuration_hash(&self) -> &str {
        &self.document.configuration_hash
    }

    /// 返回每游戏日同步 tick 数。
    #[must_use]
    pub fn ticks_per_day(&self) -> u32 {
        self.document.ticks_per_day
    }

    /// 返回每手股数。
    #[must_use]
    pub fn board_lot_size(&self) -> i64 {
        self.document.board_lot_size
    }

    /// 返回是否启用多市场通道。
    #[must_use]
    pub fn multi_instrument_enabled(&self) -> bool {
        self.document.multi_instrument_enabled
    }

    /// 返回开局市场通道上限。
    #[must_use]
    pub fn maximum_instrument_count(&self) -> u32 {
        self.document.maximum_instrument_count
    }
}

fn normalize_and_validate(
    document: &mut CampaignStartConfigurationDocument,
) -> Result<(), CampaignStartConfigurationErrorV1> {
    if document.schema_version != CAMPAIGN_START_CONFIGURATION_SCHEMA_VERSION {
        return Err(CampaignStartConfigurationErrorV1::new(
            "campaign start configuration schemaVersion must be 1",
        ));
    }
    if document.ticks_per_day == 0 || document.ticks_per_day > MAXIMUM_TICKS_PER_DAY {
        return Err(CampaignStartConfigurationErrorV1::new(
            "ticksPerDay is outside the supported range",
        ));
    }
    if document.board_lot_size <= 0 || document.board_lot_size > MAXIMUM_BOARD_LOT_SIZE {
        return Err(CampaignStartConfigurationErrorV1::new(
            "boardLotSize is outside the supported range",
        ));
    }
    if document.bootstrap_shares_outstanding_units <= 0
        || document.bootstrap_shares_outstanding_units > MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            "bootstrapSharesOutstandingUnits is outside the supported range",
        ));
    }
    Price::from_raw(document.bootstrap_fallback_price_raw).map_err(|failure| {
        CampaignStartConfigurationErrorV1::new(format!("bootstrapFallbackPriceRaw: {failure}"))
    })?;
    if document.maximum_instrument_count == 0
        || document.maximum_instrument_count > MAXIMUM_SUPPORTED_INSTRUMENTS
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            "maximumInstrumentCount is outside the supported range",
        ));
    }
    if document.minimum_market_cap_credits <= 0
        || document.maximum_market_cap_credits < document.minimum_market_cap_credits
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            "market-cap bounds must be positive and ordered",
        ));
    }
    validate_exact_hash(&document.valuation_policy_hash, "valuationPolicyHash")?;
    validate_exact_hash(&document.configuration_hash, "configurationHash")?;
    validate_policy_identifier(&document.valuation_policy_version, "valuationPolicyVersion")?;

    let policy = &mut document.company_projection_policy;
    validate_policy_identifier(
        &policy.policy_version,
        "companyProjectionPolicy.policyVersion",
    )?;
    validate_exact_hash(&policy.policy_hash, "companyProjectionPolicy.policyHash")?;
    policy.eligible_roles = normalize_enum_values(
        &policy.eligible_roles,
        &SECTOR_ROLE_ORDER,
        "companyProjectionPolicy.eligibleRoles",
    )?;
    policy.eligible_kinds = normalize_enum_values(
        &policy.eligible_kinds,
        &INDUSTRY_KIND_ORDER,
        "companyProjectionPolicy.eligibleKinds",
    )?;

    let expected = canonical_configuration_hash(document)?;
    if expected != document.configuration_hash {
        return Err(CampaignStartConfigurationErrorV1::new(
            "campaign start configuration configurationHash mismatch",
        ));
    }
    Ok(())
}

fn validate_policy_identifier(
    value: &str,
    label: &str,
) -> Result<(), CampaignStartConfigurationErrorV1> {
    if value.is_empty() || value.len() > TEXT_LIMIT {
        return Err(CampaignStartConfigurationErrorV1::new(format!(
            "{label} must be a non-empty stable identifier"
        )));
    }
    if !value
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b':'))
    {
        return Err(CampaignStartConfigurationErrorV1::new(format!(
            "{label} contains an invalid character"
        )));
    }
    Ok(())
}

fn validate_exact_hash(value: &str, label: &str) -> Result<(), CampaignStartConfigurationErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(CampaignStartConfigurationErrorV1::new(format!(
            "{label} must be a lower-case SHA-256 digest"
        )));
    }
    Ok(())
}

fn normalize_enum_values(
    values: &[String],
    order: &[&str],
    label: &str,
) -> Result<Vec<String>, CampaignStartConfigurationErrorV1> {
    if values.is_empty() {
        return Err(CampaignStartConfigurationErrorV1::new(format!(
            "{label} must not be empty"
        )));
    }
    let mut seen = std::collections::BTreeSet::new();
    for value in values {
        if !order.contains(&value.as_str()) {
            return Err(CampaignStartConfigurationErrorV1::new(format!(
                "{label} contains an unsupported value"
            )));
        }
        if !seen.insert(value.as_str()) {
            return Err(CampaignStartConfigurationErrorV1::new(format!(
                "{label} contains a duplicate value"
            )));
        }
    }
    Ok(order
        .iter()
        .filter(|candidate| seen.contains(**candidate))
        .map(|candidate| (*candidate).to_owned())
        .collect())
}

fn canonical_configuration_hash(
    document: &CampaignStartConfigurationDocument,
) -> Result<String, CampaignStartConfigurationErrorV1> {
    let mut writer = CanonicalWriter::new(CAMPAIGN_START_CONFIGURATION_HASH_DOMAIN)
        .map_err(|failure| CampaignStartConfigurationErrorV1::new(failure.to_string()))?;
    let mut fields = vec![
        CAMPAIGN_START_CONFIGURATION_SCHEMA_VERSION.to_string(),
        document.ticks_per_day.to_string(),
        document.board_lot_size.to_string(),
        document.bootstrap_shares_outstanding_units.to_string(),
        document.bootstrap_fallback_price_raw.to_string(),
        document.multi_instrument_enabled.to_string(),
        document.maximum_instrument_count.to_string(),
        document.company_projection_policy.policy_version.clone(),
    ];
    fields.extend(
        document
            .company_projection_policy
            .eligible_roles
            .iter()
            .cloned(),
    );
    fields.push("|".to_owned());
    fields.extend(
        document
            .company_projection_policy
            .eligible_kinds
            .iter()
            .cloned(),
    );
    fields.extend([
        document
            .company_projection_policy
            .allow_player_owned
            .to_string(),
        document
            .company_projection_policy
            .allow_non_functional
            .to_string(),
        document
            .company_projection_policy
            .allow_building
            .to_string(),
        document
            .company_projection_policy
            .allow_upgrading
            .to_string(),
        document.company_projection_policy.policy_hash.clone(),
        document.valuation_policy_version.clone(),
        document.minimum_market_cap_credits.to_string(),
        document.maximum_market_cap_credits.to_string(),
        document.valuation_policy_hash.clone(),
    ]);
    for field in &fields {
        writer
            .text(field)
            .map_err(|failure| CampaignStartConfigurationErrorV1::new(failure.to_string()))?;
    }
    Ok(writer.finish_hex())
}

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut output = String::with_capacity(64);
    for byte in digest {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    output
}

#[cfg(test)]
mod tests {
    use super::*;

    fn valid_document() -> CampaignStartConfigurationDocument {
        let mut document = CampaignStartConfigurationDocument {
            schema_version: 1,
            ticks_per_day: 1,
            board_lot_size: 100,
            bootstrap_shares_outstanding_units: 1_000_000,
            bootstrap_fallback_price_raw: 10_000,
            multi_instrument_enabled: true,
            maximum_instrument_count: 16,
            company_projection_policy: EconomyCompanyProjectionPolicyDocument {
                policy_version: "npc-equity-operating-company-v2".to_owned(),
                eligible_roles: vec![
                    "PRODUCTIVE".to_owned(),
                    "PROCESSING".to_owned(),
                    "SERVICES".to_owned(),
                ],
                eligible_kinds: vec!["INDUSTRY".to_owned()],
                allow_player_owned: true,
                allow_non_functional: false,
                allow_building: false,
                allow_upgrading: false,
                policy_hash: "1".repeat(64),
            },
            valuation_policy_version: "valuation-v1".to_owned(),
            minimum_market_cap_credits: 100,
            maximum_market_cap_credits: 1_000_000,
            valuation_policy_hash: "2".repeat(64),
            configuration_hash: String::new(),
        };
        document.configuration_hash =
            canonical_configuration_hash(&document).expect("canonical configuration hash");
        document
    }

    fn valid_json() -> String {
        serde_json::to_string(&valid_document()).expect("configuration JSON")
    }

    #[test]
    fn decodes_normalizes_and_hashes_configuration() {
        let json = valid_json();
        let configuration =
            CampaignStartConfigurationV1::decode_json(&json).expect("valid configuration");
        let parsed: CampaignStartConfigurationDocument =
            serde_json::from_str(configuration.canonical_json()).expect("canonical JSON");
        assert_eq!(
            parsed.company_projection_policy.eligible_roles,
            vec!["PRODUCTIVE", "PROCESSING", "SERVICES"]
        );
        assert_eq!(configuration.ticks_per_day(), 1);
        assert_eq!(configuration.board_lot_size(), 100);
        assert_eq!(configuration.state_hash().len(), 64);
        assert_eq!(
            configuration.configuration_hash(),
            "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325"
        );
    }

    #[test]
    fn rejects_mismatched_configuration_hash_and_unknown_fields() {
        let mut document = valid_document();
        document.configuration_hash = "0".repeat(64);
        let invalid = serde_json::to_string(&document).expect("invalid JSON");
        assert!(CampaignStartConfigurationV1::decode_json(&invalid).is_err());

        let mut unknown = serde_json::to_value(valid_document()).expect("value");
        unknown["unknown"] = serde_json::json!(true);
        assert!(CampaignStartConfigurationV1::decode_json(&unknown.to_string()).is_err());
    }

    #[test]
    fn rejects_duplicate_unknown_and_out_of_range_enums() {
        let mut duplicate = valid_document();
        duplicate
            .company_projection_policy
            .eligible_roles
            .push("PRODUCTIVE".to_owned());
        duplicate.configuration_hash =
            canonical_configuration_hash(&duplicate).expect("hash before validation");
        assert!(CampaignStartConfigurationV1::decode_json(
            &serde_json::to_string(&duplicate).expect("JSON")
        )
        .is_err());

        let mut unknown = valid_document();
        unknown
            .company_projection_policy
            .eligible_kinds
            .push("FICTIONAL".to_owned());
        unknown.configuration_hash =
            canonical_configuration_hash(&unknown).expect("hash before validation");
        assert!(CampaignStartConfigurationV1::decode_json(
            &serde_json::to_string(&unknown).expect("JSON")
        )
        .is_err());
    }
}
