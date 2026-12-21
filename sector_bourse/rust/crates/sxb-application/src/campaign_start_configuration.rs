//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/campaign_start_configuration.rs
//! Crate：sxb-application
//!
//! 职责：
//!   校验、构造并规范编码随战役冻结的开局配置，使市场节奏、每手股数、公司纳入范围和估值政策在保存恢复后保持不变。
//!
//! 边界与不变量：
//!   从当前已解析设置构造时使用既有市场与公司策略；恢复时只接受 schemaVersion=1 的完整对象。
//!   所有字段必须通过范围、枚举、哈希格式和规范配置摘要校验，不接受未知字段或缺失字段。
//!
//! 失败语义：
//!   非法 JSON、缺失/未知字段、越界值、重复或未知枚举、摘要不一致全部 fail closed。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use crate::player_settings_policy::{CompanySettingsPolicyV1, MarketRuntimeSettingsPolicyV1};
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
const ERROR_JSON: &str = "SXB-CAMPAIGN-START-JSON";
const ERROR_SCHEMA: &str = "SXB-CAMPAIGN-START-SCHEMA";
const ERROR_RANGE: &str = "SXB-CAMPAIGN-START-RANGE";
const ERROR_IDENTIFIER: &str = "SXB-CAMPAIGN-START-IDENTIFIER";
const ERROR_HASH: &str = "SXB-CAMPAIGN-START-HASH";
const ERROR_ENUM: &str = "SXB-CAMPAIGN-START-ENUM";
const ERROR_SETTINGS: &str = "SXB-CAMPAIGN-START-SETTINGS";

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
    diagnostic_code: &'static str,
    diagnostic: String,
}

impl CampaignStartConfigurationErrorV1 {
    fn new(diagnostic_code: &'static str, diagnostic: impl Into<String>) -> Self {
        Self {
            diagnostic_code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.diagnostic_code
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
    /// 从已经解析的市场与公司运行设置构造并校验冻结配置。
    ///
    /// 使用调用方传入的规范化策略字段和当前规范摘要公式，不读取文件、宿主设置或持久化状态。
    pub fn from_resolved_settings(
        market: &MarketRuntimeSettingsPolicyV1,
        company: &CompanySettingsPolicyV1,
    ) -> Result<Self, CampaignStartConfigurationErrorV1> {
        let ticks_per_day = u32::try_from(market.ticks_per_day).map_err(|_| {
            CampaignStartConfigurationErrorV1::new(
                ERROR_SETTINGS,
                "ticksPerDay is outside the supported range",
            )
        })?;
        let maximum_instrument_count =
            u32::try_from(market.maximum_instrument_count).map_err(|_| {
                CampaignStartConfigurationErrorV1::new(
                    ERROR_SETTINGS,
                    "maximumInstrumentCount is outside the supported range",
                )
            })?;
        let policy = &company.projection_policy;
        let document = CampaignStartConfigurationDocument {
            schema_version: CAMPAIGN_START_CONFIGURATION_SCHEMA_VERSION,
            ticks_per_day,
            board_lot_size: market.board_lot_size,
            bootstrap_shares_outstanding_units: company.bootstrap_shares_outstanding_units,
            bootstrap_fallback_price_raw: company.bootstrap_fallback_price.raw(),
            multi_instrument_enabled: market.multi_instrument_enabled,
            maximum_instrument_count,
            company_projection_policy: EconomyCompanyProjectionPolicyDocument {
                policy_version: policy.policy_version().to_owned(),
                eligible_roles: policy
                    .eligible_roles()
                    .iter()
                    .map(|role| role.as_str().to_owned())
                    .collect(),
                eligible_kinds: policy
                    .eligible_kinds()
                    .iter()
                    .map(|kind| kind.persisted_name().to_owned())
                    .collect(),
                allow_player_owned: policy.allow_player_owned(),
                allow_non_functional: policy.allow_non_functional(),
                allow_building: policy.allow_building(),
                allow_upgrading: policy.allow_upgrading(),
                policy_hash: policy.policy_hash().to_owned(),
            },
            valuation_policy_version: company.valuation_policy.policy_version().to_owned(),
            minimum_market_cap_credits: company.valuation_policy.minimum_market_cap_credits(),
            maximum_market_cap_credits: company.valuation_policy.maximum_market_cap_credits(),
            valuation_policy_hash: company.valuation_policy.policy_hash().to_owned(),
            configuration_hash: String::new(),
        };
        Self::from_document(document, false)
    }

    /// 从严格 JSON 解码、规范化并校验开局配置。
    pub fn decode_json(source: &str) -> Result<Self, CampaignStartConfigurationErrorV1> {
        let document: CampaignStartConfigurationDocument =
            serde_json::from_str(source).map_err(|failure| {
                CampaignStartConfigurationErrorV1::new(
                    ERROR_JSON,
                    format!("campaign start configuration JSON: {failure}"),
                )
            })?;
        Self::from_document(document, true)
    }

    fn from_document(
        mut document: CampaignStartConfigurationDocument,
        verify_configuration_hash: bool,
    ) -> Result<Self, CampaignStartConfigurationErrorV1> {
        normalize_and_validate(&mut document, verify_configuration_hash)?;
        let expected_hash = canonical_configuration_hash(&document)?;
        if verify_configuration_hash {
            if expected_hash != document.configuration_hash {
                return Err(CampaignStartConfigurationErrorV1::new(
                    ERROR_HASH,
                    "campaign start configuration configurationHash mismatch",
                ));
            }
        } else {
            document.configuration_hash = expected_hash;
        }
        Self::finish(document)
    }

    fn finish(
        document: CampaignStartConfigurationDocument,
    ) -> Result<Self, CampaignStartConfigurationErrorV1> {
        let canonical_json = serde_json::to_string(&document).map_err(|failure| {
            CampaignStartConfigurationErrorV1::new(
                ERROR_JSON,
                format!("campaign start configuration canonical JSON: {failure}"),
            )
        })?;
        let state_hash = sha256_hex(canonical_json.as_bytes());
        Ok(Self {
            document,
            canonical_json,
            state_hash,
        })
    }

    /// 返回当前已校验配置的规范 JSON 编码。
    #[must_use]
    pub fn encode_canonical_json(&self) -> &str {
        &self.canonical_json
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

    /// 返回 bootstrap 发行股本。
    #[must_use]
    pub fn bootstrap_shares_outstanding_units(&self) -> i64 {
        self.document.bootstrap_shares_outstanding_units
    }

    /// 返回无可用 mark 时的定点回退价格原始值。
    #[must_use]
    pub fn bootstrap_fallback_price_raw(&self) -> i64 {
        self.document.bootstrap_fallback_price_raw
    }

    /// 返回公司投影政策版本。
    #[must_use]
    pub fn company_projection_policy_version(&self) -> &str {
        &self.document.company_projection_policy.policy_version
    }

    /// 返回按规范顺序排列的合格经济角色。
    #[must_use]
    pub fn eligible_roles(&self) -> &[String] {
        &self.document.company_projection_policy.eligible_roles
    }

    /// 返回按规范顺序排列的合格来源类型。
    #[must_use]
    pub fn eligible_kinds(&self) -> &[String] {
        &self.document.company_projection_policy.eligible_kinds
    }

    /// 返回是否允许玩家拥有的市场。
    #[must_use]
    pub fn allow_player_owned(&self) -> bool {
        self.document.company_projection_policy.allow_player_owned
    }

    /// 返回是否允许非功能性行业。
    #[must_use]
    pub fn allow_non_functional(&self) -> bool {
        self.document.company_projection_policy.allow_non_functional
    }

    /// 返回是否允许建设中行业。
    #[must_use]
    pub fn allow_building(&self) -> bool {
        self.document.company_projection_policy.allow_building
    }

    /// 返回是否允许升级中行业。
    #[must_use]
    pub fn allow_upgrading(&self) -> bool {
        self.document.company_projection_policy.allow_upgrading
    }

    /// 返回公司投影政策哈希。
    #[must_use]
    pub fn company_projection_policy_hash(&self) -> &str {
        &self.document.company_projection_policy.policy_hash
    }

    /// 返回冻结的估值政策版本。
    #[must_use]
    pub fn valuation_policy_version(&self) -> &str {
        &self.document.valuation_policy_version
    }

    /// 返回冻结的模型市值下限。
    #[must_use]
    pub fn minimum_market_cap_credits(&self) -> i64 {
        self.document.minimum_market_cap_credits
    }

    /// 返回冻结的模型市值上限。
    #[must_use]
    pub fn maximum_market_cap_credits(&self) -> i64 {
        self.document.maximum_market_cap_credits
    }

    /// 返回冻结的估值政策哈希。
    #[must_use]
    pub fn valuation_policy_hash(&self) -> &str {
        &self.document.valuation_policy_hash
    }
}

fn normalize_and_validate(
    document: &mut CampaignStartConfigurationDocument,
    require_configuration_hash: bool,
) -> Result<(), CampaignStartConfigurationErrorV1> {
    if document.schema_version != CAMPAIGN_START_CONFIGURATION_SCHEMA_VERSION {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_SCHEMA,
            "campaign start configuration schemaVersion must be 1",
        ));
    }
    if document.ticks_per_day == 0 || document.ticks_per_day > MAXIMUM_TICKS_PER_DAY {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_RANGE,
            "ticksPerDay is outside the supported range",
        ));
    }
    if document.board_lot_size <= 0 || document.board_lot_size > MAXIMUM_BOARD_LOT_SIZE {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_RANGE,
            "boardLotSize is outside the supported range",
        ));
    }
    if document.bootstrap_shares_outstanding_units <= 0
        || document.bootstrap_shares_outstanding_units > MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_RANGE,
            "bootstrapSharesOutstandingUnits is outside the supported range",
        ));
    }
    Price::from_raw(document.bootstrap_fallback_price_raw).map_err(|failure| {
        CampaignStartConfigurationErrorV1::new(
            ERROR_RANGE,
            format!("bootstrapFallbackPriceRaw: {failure}"),
        )
    })?;
    if document.maximum_instrument_count == 0
        || document.maximum_instrument_count > MAXIMUM_SUPPORTED_INSTRUMENTS
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_RANGE,
            "maximumInstrumentCount is outside the supported range",
        ));
    }
    if document.minimum_market_cap_credits <= 0
        || document.maximum_market_cap_credits < document.minimum_market_cap_credits
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_RANGE,
            "market-cap bounds must be positive and ordered",
        ));
    }
    validate_exact_hash(&document.valuation_policy_hash, "valuationPolicyHash")?;
    if require_configuration_hash {
        validate_exact_hash(&document.configuration_hash, "configurationHash")?;
    }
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
    Ok(())
}

fn validate_policy_identifier(
    value: &str,
    label: &str,
) -> Result<(), CampaignStartConfigurationErrorV1> {
    if value.is_empty() || value.len() > TEXT_LIMIT {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_IDENTIFIER,
            format!("{label} must be a non-empty stable identifier"),
        ));
    }
    if !value
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b':'))
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_IDENTIFIER,
            format!("{label} contains an invalid character"),
        ));
    }
    Ok(())
}

fn validate_exact_hash(value: &str, label: &str) -> Result<(), CampaignStartConfigurationErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_HASH,
            format!("{label} must be a lower-case SHA-256 digest"),
        ));
    }
    Ok(())
}

fn normalize_enum_values(
    values: &[String],
    order: &[&str],
    label: &str,
) -> Result<Vec<String>, CampaignStartConfigurationErrorV1> {
    if values.is_empty() {
        return Err(CampaignStartConfigurationErrorV1::new(
            ERROR_ENUM,
            format!("{label} must not be empty"),
        ));
    }
    let mut seen = std::collections::BTreeSet::new();
    for value in values {
        if !order.contains(&value.as_str()) {
            return Err(CampaignStartConfigurationErrorV1::new(
                ERROR_ENUM,
                format!("{label} contains an unsupported value"),
            ));
        }
        if !seen.insert(value.as_str()) {
            return Err(CampaignStartConfigurationErrorV1::new(
                ERROR_ENUM,
                format!("{label} contains a duplicate value"),
            ));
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
    let mut writer =
        CanonicalWriter::new(CAMPAIGN_START_CONFIGURATION_HASH_DOMAIN).map_err(|failure| {
            CampaignStartConfigurationErrorV1::new(ERROR_HASH, failure.to_string())
        })?;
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
        writer.text(field).map_err(|failure| {
            CampaignStartConfigurationErrorV1::new(ERROR_HASH, failure.to_string())
        })?;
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
    use crate::player_settings_policy::{
        resolve_company_settings, resolve_market_runtime_settings, CompanySettingsInputV1,
        MarketRuntimeSettingsInputV1,
    };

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
        assert_eq!(
            configuration.encode_canonical_json(),
            format!(
                concat!(
                    "{{\"schemaVersion\":1,\"ticksPerDay\":1,\"boardLotSize\":100,",
                    "\"bootstrapSharesOutstandingUnits\":1000000,",
                    "\"bootstrapFallbackPriceRaw\":10000,",
                    "\"multiInstrumentEnabled\":true,\"maximumInstrumentCount\":16,",
                    "\"companyProjectionPolicy\":{{\"policyVersion\":",
                    "\"npc-equity-operating-company-v2\",\"eligibleRoles\":",
                    "[\"PRODUCTIVE\",\"PROCESSING\",\"SERVICES\"],",
                    "\"eligibleKinds\":[\"INDUSTRY\"],\"allowPlayerOwned\":true,",
                    "\"allowNonFunctional\":false,\"allowBuilding\":false,",
                    "\"allowUpgrading\":false,\"policyHash\":\"{}\"}},",
                    "\"valuationPolicyVersion\":\"valuation-v1\",",
                    "\"minimumMarketCapCredits\":100,\"maximumMarketCapCredits\":1000000,",
                    "\"valuationPolicyHash\":\"{}\",\"configurationHash\":\"{}\"}}"
                ),
                "1".repeat(64),
                "2".repeat(64),
                "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325"
            )
        );
        let round_trip =
            CampaignStartConfigurationV1::decode_json(configuration.encode_canonical_json())
                .expect("canonical round trip");
        assert_eq!(
            round_trip.configuration_hash(),
            configuration.configuration_hash()
        );
        assert_eq!(round_trip.state_hash(), configuration.state_hash());
    }

    #[test]
    fn normalizes_enum_order_before_hashing() {
        let mut unordered = valid_document();
        unordered.company_projection_policy.eligible_roles = vec![
            "SERVICES".to_owned(),
            "PRODUCTIVE".to_owned(),
            "PROCESSING".to_owned(),
        ];
        unordered.configuration_hash =
            "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325".to_owned();
        let decoded = CampaignStartConfigurationV1::decode_json(
            &serde_json::to_string(&unordered).expect("unordered JSON"),
        )
        .expect("unordered enum set is normalized");
        assert_eq!(
            decoded.eligible_roles(),
            ["PRODUCTIVE", "PROCESSING", "SERVICES"]
                .map(str::to_owned)
                .as_slice()
        );
        assert_eq!(
            decoded.configuration_hash(),
            "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325"
        );
    }

    #[test]
    fn constructs_frozen_configuration_from_resolved_settings() {
        let market = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1::default());
        let company =
            resolve_company_settings(&CompanySettingsInputV1::default()).expect("company defaults");
        let configuration =
            CampaignStartConfigurationV1::from_resolved_settings(&market.policy, &company)
                .expect("frozen configuration");
        let restored =
            CampaignStartConfigurationV1::decode_json(configuration.encode_canonical_json())
                .expect("encoded configuration decodes");
        assert_eq!(configuration, restored);
        assert_eq!(configuration.ticks_per_day(), 1);
        assert_eq!(configuration.board_lot_size(), 100);
        assert_eq!(configuration.maximum_instrument_count(), 100);
        assert_eq!(configuration.configuration_hash().len(), 64);
        assert_eq!(configuration.state_hash().len(), 64);
        assert_eq!(
            configuration.eligible_roles(),
            &company
                .projection_policy
                .eligible_roles()
                .iter()
                .map(|role| role.as_str().to_owned())
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn from_resolved_settings_revalidates_injected_policy_fields() {
        let market = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1::default());
        let company =
            resolve_company_settings(&CompanySettingsInputV1::default()).expect("company defaults");

        let mut invalid_market = market.policy.clone();
        invalid_market.maximum_instrument_count = 0;
        assert_eq!(
            CampaignStartConfigurationV1::from_resolved_settings(&invalid_market, &company)
                .expect_err("zero instrument count")
                .diagnostic_code(),
            ERROR_RANGE
        );

        let mut invalid_company = company;
        invalid_company.bootstrap_shares_outstanding_units = 0;
        assert_eq!(
            CampaignStartConfigurationV1::from_resolved_settings(&market.policy, &invalid_company)
                .expect_err("zero bootstrap shares")
                .diagnostic_code(),
            ERROR_RANGE
        );
    }

    #[test]
    fn rejects_mismatched_configuration_hash_and_unknown_fields() {
        let mut document = valid_document();
        document.configuration_hash = "0".repeat(64);
        let invalid = serde_json::to_string(&document).expect("invalid JSON");
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(&invalid)
                .expect_err("mismatched hash")
                .diagnostic_code(),
            ERROR_HASH
        );

        let mut unknown = serde_json::to_value(valid_document()).expect("value");
        unknown["unknown"] = serde_json::json!(true);
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(&unknown.to_string())
                .expect_err("unknown field")
                .diagnostic_code(),
            ERROR_JSON
        );

        let mut missing = serde_json::to_value(valid_document()).expect("value");
        missing
            .as_object_mut()
            .expect("object")
            .remove("boardLotSize");
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(&missing.to_string())
                .expect_err("missing field")
                .diagnostic_code(),
            ERROR_JSON
        );

        let duplicate_field =
            valid_json().replace("\"ticksPerDay\":1", "\"ticksPerDay\":1,\"ticksPerDay\":1");
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(&duplicate_field)
                .expect_err("duplicate field")
                .diagnostic_code(),
            ERROR_JSON
        );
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
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(
                &serde_json::to_string(&duplicate).expect("JSON")
            )
            .expect_err("duplicate role")
            .diagnostic_code(),
            ERROR_ENUM
        );

        let mut unknown = valid_document();
        unknown
            .company_projection_policy
            .eligible_kinds
            .push("FICTIONAL".to_owned());
        unknown.configuration_hash =
            canonical_configuration_hash(&unknown).expect("hash before validation");
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(
                &serde_json::to_string(&unknown).expect("JSON")
            )
            .expect_err("unknown kind")
            .diagnostic_code(),
            ERROR_ENUM
        );

        let mut unknown_role = valid_document();
        unknown_role
            .company_projection_policy
            .eligible_roles
            .push("FICTIONAL".to_owned());
        unknown_role.configuration_hash =
            canonical_configuration_hash(&unknown_role).expect("hash before validation");
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(
                &serde_json::to_string(&unknown_role).expect("JSON")
            )
            .expect_err("unknown role")
            .diagnostic_code(),
            ERROR_ENUM
        );

        let mut empty = valid_document();
        empty.company_projection_policy.eligible_roles.clear();
        empty.configuration_hash =
            canonical_configuration_hash(&empty).expect("hash before validation");
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(
                &serde_json::to_string(&empty).expect("JSON")
            )
            .expect_err("empty roles")
            .diagnostic_code(),
            ERROR_ENUM
        );
    }

    #[test]
    fn rejects_wrong_schema_ranges_and_malformed_digests() {
        let mut wrong_schema = valid_document();
        wrong_schema.schema_version = 2;
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(
                &serde_json::to_string(&wrong_schema).expect("JSON")
            )
            .expect_err("wrong schema")
            .diagnostic_code(),
            ERROR_SCHEMA
        );

        let mutations: [fn(&mut CampaignStartConfigurationDocument); 7] = [
            |document: &mut CampaignStartConfigurationDocument| document.ticks_per_day = 0,
            |document: &mut CampaignStartConfigurationDocument| document.board_lot_size = 0,
            |document: &mut CampaignStartConfigurationDocument| {
                document.bootstrap_shares_outstanding_units =
                    MAXIMUM_BOOTSTRAP_SHARES_OUTSTANDING + 1;
            },
            |document: &mut CampaignStartConfigurationDocument| {
                document.bootstrap_fallback_price_raw = -1;
            },
            |document: &mut CampaignStartConfigurationDocument| {
                document.maximum_instrument_count = MAXIMUM_SUPPORTED_INSTRUMENTS + 1;
            },
            |document: &mut CampaignStartConfigurationDocument| {
                document.minimum_market_cap_credits = 0;
            },
            |document: &mut CampaignStartConfigurationDocument| {
                document.maximum_market_cap_credits = document.minimum_market_cap_credits - 1;
            },
        ];
        for mutate in mutations {
            let mut document = valid_document();
            mutate(&mut document);
            assert_eq!(
                CampaignStartConfigurationV1::decode_json(
                    &serde_json::to_string(&document).expect("JSON")
                )
                .expect_err("out of range")
                .diagnostic_code(),
                ERROR_RANGE
            );
        }

        let mut bad_valuation_hash = valid_document();
        bad_valuation_hash.valuation_policy_hash = "A".repeat(64);
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(
                &serde_json::to_string(&bad_valuation_hash).expect("JSON")
            )
            .expect_err("malformed valuation hash")
            .diagnostic_code(),
            ERROR_HASH
        );

        let malformed = valid_json().replace(&valid_document().configuration_hash, &"A".repeat(64));
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(&malformed)
                .expect_err("malformed configuration hash")
                .diagnostic_code(),
            ERROR_HASH
        );

        let mut bad_policy_identifier = valid_document();
        bad_policy_identifier.valuation_policy_version = "has space".to_owned();
        bad_policy_identifier.configuration_hash =
            canonical_configuration_hash(&bad_policy_identifier).expect("hash before validation");
        assert_eq!(
            CampaignStartConfigurationV1::decode_json(
                &serde_json::to_string(&bad_policy_identifier).expect("JSON")
            )
            .expect_err("invalid identifier")
            .diagnostic_code(),
            ERROR_IDENTIFIER
        );
    }
}
