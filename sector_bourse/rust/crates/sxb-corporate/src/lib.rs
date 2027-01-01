//! NPC 公司身份、规范化市场观察、生命周期状态和 COMPANIES/CORPORATE owner part 的权威值。
//!
//! 本 crate 负责确定性公司身份、观察批次、生命周期快照/事件/批次、规范哈希和严格 JSON，
//! 并导出 generation 绑定的 COMPANIES 与 CORPORATE part。CORPORATE 的 settlement 子载荷只能
//! 通过 `sxb-settlement` owner 解码器验证，本 crate 不重建其 schema。
//!
//! 公共生命周期值不实现反序列化，调用方必须走受检快照解码器，避免绕过构造和子哈希校验。
//! 本 crate 不检查实时游戏市场、不执行结算、不写 StateStore；物理保存和游戏进程恢复仍由外层
//! 适配器负责。
//!
//! 最近修改：2026-12-28

#![deny(missing_docs)]

use serde::de::Error as DeError;
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter, Write as _};
use std::sync::Arc;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
};
use sxb_types::{DomainError, RatePpm};

mod company_day;
mod company_lifecycle_engine;
mod dividend;
mod dividend_runtime;
mod dividend_runtime_codec;
mod ipo;
mod mobile_operating;
mod quarterly_financial;
mod shutdown_baseline;
mod state_parts;

pub use company_day::{
    decode_company_day_snapshot, decode_company_day_snapshot_binary,
    decode_company_day_snapshot_binary_with_state_hash_candidates, encode_company_day_snapshot,
    encode_company_day_snapshot_binary, CompanyDayCandidateV1, CompanyDayDomainV1, CompanyDayError,
    CompanyDayErrorCodeV1, CompanyDayMutationResultV1, CompanyDayMutationStatusV1,
    CompanyDayObservationV1, CompanyDayReasonCodeV1, CompanyDaySnapshotV1,
    ShutdownBaselineDispositionV1, ShutdownBaselineObservationV1,
};
pub use company_lifecycle_engine::{
    company_catalog_sector_profile_id, company_lifecycle_event_id, company_lifecycle_event_key,
    company_market_fingerprint_set_hash, company_ownership_evidence_hash, decode_company_catalog,
    decode_company_catalog_binary, encode_company_catalog, encode_company_catalog_binary,
    CompanyCatalogEntryV1, CompanyCatalogV1, CompanyLifecycleEngineV1,
    CompanyLifecycleMutationResultV1, CompanyLifecycleMutationStatusV1, CompanyLifecyclePolicyV1,
    CompanySettlementCandidateV1,
};
pub use dividend::{
    DividendActionStatusV1, DividendActionV1, DividendClaimStatusV1, DividendClaimV1,
    DividendEntitlementDirectionV1, DividendError, DividendRegistryV1,
};
pub use dividend_runtime::{
    explicit_dividend_period, resolve_monthly_report_period, DividendActionMutationV1,
    DividendIncomeDomainClaimV1, DividendIncomeDomainKeyV1, DividendIncomeDomainKindV1,
    DividendMonthlyReportClaimLineV1, DividendMonthlyReportDomainResultV1, DividendPaymentBatchV1,
    DividendPaymentItemV1, DividendPaymentMutationV1, DividendPaymentReceiptV1,
    DividendPaymentStatusV1, DividendPositionSnapshotV1, DividendRecordDayResultV1,
    DividendRecordInputReceiptV1, DividendRuntimeError, DividendRuntimeErrorCodeV1,
    DividendRuntimeOutcomeV1, DividendRuntimeOwnerV1, DividendRuntimeRekeyV1,
    DividendServiceAdvanceV1, MonthlyReportPeriodResolutionV1, DIVIDEND_RUNTIME_SCHEMA_VERSION,
    EXPLICIT_DIVIDEND_DOMAIN_POLICY_VERSION_V1, MONTHLY_REPORT_DIVIDEND_DOMAIN_OWNER_V1,
};
pub use dividend_runtime_codec::{
    decode_dividend_runtime_snapshot, decode_dividend_runtime_snapshot_binary,
    encode_dividend_runtime_snapshot, encode_dividend_runtime_snapshot_binary,
};
pub use ipo::ipo_codec::{
    decode_ipo_application_book_snapshot, encode_ipo_application_book_snapshot,
    IPO_APPLICATION_BOOK_SNAPSHOT_SCHEMA_VERSION, MAX_IPO_APPLICATION_BOOK_SNAPSHOT_BYTES_V1,
};
pub use ipo::{
    IpoApplicationBookSnapshotV1, IpoApplicationBookV1, IpoApplicationSnapshotV1,
    IpoApplicationStatusV1, IpoApplicationSubmissionInputV1, IpoApplicationSubmissionV1,
    IpoCancellationReasonV1, IpoCancellationResultV1, IpoCancellationV1, IpoCashDestinationV1,
    IpoCashIntentKindV1, IpoCashIntentV1, IpoCashSourceV1, IpoDisclosureInputV1, IpoDisclosureV1,
    IpoError, IpoErrorCodeV1, IpoEscrowScheduleV1, IpoExpiryResultV1, IpoListingPlanV1,
    IpoListingResultV1, IpoPolicyV1, IpoPricingInputV1, IpoPricingResultV1, IpoPricingV1,
    IpoReleaseAcknowledgementResultV1, IpoReleaseRequestResultV1, IpoRoadshowResultV1,
    IpoRoadshowV1, IpoSubmissionResultV1, IpoTrancheKindV1, IpoTrancheStatusV1,
    IpoTransitionStatusV1, IpoUnlockBlockerV1, IpoUnlockEvidenceV1, PlayerIpoApplicationV1,
};
pub use mobile_operating::{
    mobile_income_cap_for_fixed, MobileOperatingLedgerV1, MobileOperatingObservationV1,
    MOBILE_OPERATING_POLICY_VERSION_V1,
};
pub use quarterly_financial::{
    is_quarter_close_game_day, quarter_index_for_game_day, CompanyFinancialQuarterFactV1,
    CompanyQuarterlyFinancialObservationV1, InstrumentQuarterlyFinancialHistoryV1,
    QuarterlyFinancialHistoryV1, DAYS_PER_FINANCIAL_QUARTER_V1,
    MAX_FINANCIAL_QUARTERS_PER_COMPANY_V1, QUARTERLY_FINANCIAL_HISTORY_POLICY_VERSION_V1,
};
pub use shutdown_baseline::{
    decode_industry_disruption_ledger, decode_industry_disruption_ledger_binary,
    encode_industry_disruption_ledger, encode_industry_disruption_ledger_binary,
    IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionLedgerSnapshotV1,
    EMPTY_INDUSTRY_DISRUPTION_GAME_DAY_V1,
};
pub use state_parts::{
    CompaniesStatePartV1, CorporateOwnerPartSetV1, CorporateStateDomainV1, CorporateStatePartKeyV1,
    CorporateStatePartV1,
};

const COMPANY_ID_DOMAIN: &str = "NPC_COMPANY_ID_V1";

/// 从稳定目录来源派生跨机器一致的目录公司编号。
pub fn derive_company_portable_id_v1(
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
) -> Result<String, CompanyError> {
    let origin = CompanyCatalogOriginV1::new(source_mod_id, faction_id, category_id, profile_id)?;
    compute_portable_company_id(&origin)
}

/// 稳定的公司聚合形式。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompanyAggregationKindV1 {
    /// 按势力与星区形成的默认 NPC 联合体。
    FactionSectorConsortium,
    /// 从单一市场拆分并独立建模的公司。
    IndependentMarketCompany,
    /// 由正式目录可移植编号确定身份的目录公司。
    CatalogPortableCompany,
}

impl CompanyAggregationKindV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::FactionSectorConsortium => "FACTION_SECTOR_CONSORTIUM",
            Self::IndependentMarketCompany => "INDEPENDENT_MARKET_COMPANY",
            Self::CatalogPortableCompany => "CATALOG_PORTABLE_COMPANY",
        }
    }
}

/// 目录公司可移植编号的不可变派生来源。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyCatalogOriginV1 {
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

impl CompanyCatalogOriginV1 {
    /// 创建一个经过稳定标识校验的目录来源。
    pub fn new(
        source_mod_id: String,
        faction_id: String,
        category_id: String,
        profile_id: String,
    ) -> Result<Self, CompanyError> {
        // Starsector Mod/势力 ID 可以包含空格或连字符；目录身份只要求稳定、非控制文本，
        // 不能在这里把合法 Mod ID 收紧成 ASCII 标识符，否则可移植编号无法覆盖真实目录。
        let source_mod_id = require_stable_catalog_text(source_mod_id, "sourceModId", 128)?;
        let faction_id = require_stable_catalog_text(faction_id, "factionId", 128)?;
        Ok(Self {
            source_mod_id,
            faction_id,
            category_id: require_identifier(category_id, "categoryId", 64)?,
            profile_id: require_identifier(profile_id, "profileId", 192)?,
        })
    }

    /// 返回来源 Mod 身份。
    #[must_use]
    pub fn source_mod_id(&self) -> &str {
        &self.source_mod_id
    }

    /// 返回势力身份。
    #[must_use]
    pub fn faction_id(&self) -> &str {
        &self.faction_id
    }

    /// 返回目录类别身份。
    #[must_use]
    pub fn category_id(&self) -> &str {
        &self.category_id
    }

    /// 返回画像身份。
    #[must_use]
    pub fn profile_id(&self) -> &str {
        &self.profile_id
    }
}

/// 已观察市场的所有权类别。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompanyMarketOwnership {
    /// 由 NPC 势力控制。
    Npc,
    /// 玩家拥有的市场，不进入默认 NPC 聚合。
    Player,
    /// 所有权未知，不得按正常 NPC 市场处理。
    Unknown,
}

impl CompanyMarketOwnership {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Npc => "NPC",
            Self::Player => "PLAYER",
            Self::Unknown => "UNKNOWN",
        }
    }
}

/// 已观察市场的可见性和叙事类别。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompanyMarketVisibility {
    /// 可见，可进入正常 NPC 聚合。
    Visible,
    /// 隐藏，仅保留用于诊断。
    Hidden,
    /// 临时市场，不能单独创建永久 NPC 公司。
    Temporary,
    /// 仅用于剧情，不进入默认 NPC 全集。
    Story,
}

impl CompanyMarketVisibility {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Visible => "VISIBLE",
            Self::Hidden => "HIDDEN",
            Self::Temporary => "TEMPORARY",
            Self::Story => "STORY",
        }
    }
}

/// 稳定 NPC 公司身份。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyIdentityV1 {
    company_id: String,
    aggregation_kind: CompanyAggregationKindV1,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: u64,
    display_name_key: String,
    catalog_origin: Option<CompanyCatalogOriginV1>,
}

impl CompanyIdentityV1 {
    /// 创建一个稳定身份，并派生规范公司编号。
    pub fn new(
        aggregation_kind: CompanyAggregationKindV1,
        faction_id: String,
        normalized_sector: String,
        independent_market_id: Option<String>,
        generation: u64,
        display_name_key: String,
    ) -> Result<Self, CompanyError> {
        let faction_id = require_identifier(faction_id, "factionId", 128)?;
        let normalized_sector = require_identifier(normalized_sector, "normalizedSector", 128)?;
        let independent_market_id = independent_market_id
            .map(|value| require_identifier(value, "independentMarketId", 128))
            .transpose()?;
        let display_name_key = require_display_key(display_name_key)?;
        require_java_long(generation, "generation")?;
        if aggregation_kind == CompanyAggregationKindV1::CatalogPortableCompany {
            return Err(CompanyError::new(
                "catalog portable company requires catalog origin",
            ));
        }
        if aggregation_kind == CompanyAggregationKindV1::FactionSectorConsortium
            && independent_market_id.is_some()
        {
            return Err(CompanyError::new(
                "faction-sector consortium cannot bind one market",
            ));
        }
        if aggregation_kind == CompanyAggregationKindV1::IndependentMarketCompany
            && independent_market_id.is_none()
        {
            return Err(CompanyError::new(
                "independent market company requires a market identity",
            ));
        }
        let company_id = compute_company_id(
            aggregation_kind,
            &faction_id,
            &normalized_sector,
            independent_market_id.as_deref(),
        )?;
        Ok(Self {
            company_id,
            aggregation_kind,
            faction_id,
            normalized_sector,
            independent_market_id,
            generation,
            display_name_key,
            catalog_origin: None,
        })
    }

    /// 从正式目录来源创建可移植目录公司身份。
    pub fn from_catalog(
        catalog_origin: CompanyCatalogOriginV1,
        normalized_sector: String,
        generation: u64,
        display_name_key: String,
    ) -> Result<Self, CompanyError> {
        let normalized_sector = require_identifier(normalized_sector, "normalizedSector", 128)?;
        let display_name_key = require_display_key(display_name_key)?;
        require_java_long(generation, "generation")?;
        if !category_for_sector(&normalized_sector)
            .eq_ignore_ascii_case(catalog_origin.category_id.as_str())
        {
            return Err(CompanyError::new(
                "catalog portable company sector disagrees with origin category",
            ));
        }
        let faction_id = catalog_origin.faction_id.clone();
        let company_id = compute_portable_company_id(&catalog_origin)?;
        Ok(Self {
            company_id,
            aggregation_kind: CompanyAggregationKindV1::CatalogPortableCompany,
            faction_id,
            normalized_sector,
            independent_market_id: None,
            generation,
            display_name_key,
            catalog_origin: Some(catalog_origin),
        })
    }

    /// 返回稳定公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回聚合 form。
    #[must_use]
    pub const fn aggregation_kind(&self) -> CompanyAggregationKindV1 {
        self.aggregation_kind
    }

    /// 返回势力身份。
    #[must_use]
    pub fn faction_id(&self) -> &str {
        &self.faction_id
    }

    /// 返回规范化星区身份。
    #[must_use]
    pub fn normalized_sector(&self) -> &str {
        &self.normalized_sector
    }

    /// 返回可选独立市场身份。
    #[must_use]
    pub fn independent_market_id(&self) -> Option<&str> {
        self.independent_market_id.as_deref()
    }

    /// 返回公司代。
    #[must_use]
    pub const fn generation(&self) -> u64 {
        self.generation
    }

    /// 返回稳定 display resource 键。
    #[must_use]
    pub fn display_name_key(&self) -> &str {
        &self.display_name_key
    }

    /// 返回目录派生来源；旧身份为空。
    #[must_use]
    pub fn catalog_origin(&self) -> Option<&CompanyCatalogOriginV1> {
        self.catalog_origin.as_ref()
    }

    /// 返回同身份值 在新 代。
    pub fn with_generation(&self, generation: u64) -> Result<Self, CompanyError> {
        if let Some(origin) = &self.catalog_origin {
            return Self::from_catalog(
                origin.clone(),
                self.normalized_sector.clone(),
                generation,
                self.display_name_key.clone(),
            );
        }
        Self::new(
            self.aggregation_kind,
            self.faction_id.clone(),
            self.normalized_sector.clone(),
            self.independent_market_id.clone(),
            generation,
            self.display_name_key.clone(),
        )
    }
}

/// 规范化市场观察使用由默认 NPC 公司聚合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyMarketObservationV1 {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Option<String>,
    ownership: CompanyMarketOwnership,
    visibility: CompanyMarketVisibility,
    normalized_sector: String,
    sector_classified: bool,
    coverage: RatePpm,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    readable: bool,
    active_economy: bool,
    market_generation: u64,
    replacement_evidence: bool,
}

impl CompanyMarketObservationV1 {
    /// 创建一个已校验市场观察。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        market_id: String,
        market_instance_id: String,
        market_fingerprint_hash: String,
        owner_faction_id: Option<String>,
        ownership: CompanyMarketOwnership,
        visibility: CompanyMarketVisibility,
        normalized_sector: String,
        sector_classified: bool,
        coverage: RatePpm,
        economic_flow_proxy: u64,
        asset_proxy: u64,
        readable: bool,
        active_economy: bool,
        market_generation: u64,
        replacement_evidence: bool,
    ) -> Result<Self, CompanyError> {
        let market_id = require_identifier(market_id, "marketId", 128)?;
        let market_instance_id = require_identifier(market_instance_id, "marketInstanceId", 128)?;
        let market_fingerprint_hash =
            require_hash(market_fingerprint_hash, "marketFingerprintHash")?;
        let owner_faction_id = owner_faction_id
            .map(|value| require_identifier(value, "ownerFactionId", 128))
            .transpose()?;
        let normalized_sector = require_identifier(normalized_sector, "normalizedSector", 128)?;
        require_java_long(economic_flow_proxy, "economicFlowProxy")?;
        require_java_long(asset_proxy, "assetProxy")?;
        require_java_long(market_generation, "marketGeneration")?;
        if ownership == CompanyMarketOwnership::Npc && owner_faction_id.is_none() {
            return Err(CompanyError::new(
                "NPC market observations require an owner faction",
            ));
        }
        Ok(Self {
            market_id,
            market_instance_id,
            market_fingerprint_hash,
            owner_faction_id,
            ownership,
            visibility,
            normalized_sector,
            sector_classified,
            coverage,
            economic_flow_proxy,
            asset_proxy,
            readable,
            active_economy,
            market_generation,
            replacement_evidence,
        })
    }

    /// 判断观察是符合条件用于默认 NPC 聚合。
    #[must_use]
    pub fn eligible_for_default_npc_aggregation(&self) -> bool {
        self.ownership == CompanyMarketOwnership::Npc
            && self.visibility == CompanyMarketVisibility::Visible
            && self.readable
            && self.active_economy
    }

    /// 判断观察是否可用于默认公司生命周期聚合；玩家与 NPC 的可见活跃市场同权。
    #[must_use]
    pub fn eligible_for_default_company_aggregation(&self) -> bool {
        matches!(
            self.ownership,
            CompanyMarketOwnership::Npc | CompanyMarketOwnership::Player
        ) && self.visibility == CompanyMarketVisibility::Visible
            && self.readable
            && self.active_economy
    }

    /// 返回市场身份。
    #[must_use]
    pub fn market_id(&self) -> &str {
        &self.market_id
    }

    /// 返回规范化 SXB market-instance 身份。
    #[must_use]
    pub fn market_instance_id(&self) -> &str {
        &self.market_instance_id
    }

    /// 返回市场 fingerprint 哈希。
    #[must_use]
    pub fn market_fingerprint_hash(&self) -> &str {
        &self.market_fingerprint_hash
    }

    /// 返回可选 owner 势力身份。
    #[must_use]
    pub fn owner_faction_id(&self) -> Option<&str> {
        self.owner_faction_id.as_deref()
    }

    /// 返回所有权类别。
    #[must_use]
    pub const fn ownership(&self) -> CompanyMarketOwnership {
        self.ownership
    }

    /// 返回可见性类别。
    #[must_use]
    pub const fn visibility(&self) -> CompanyMarketVisibility {
        self.visibility
    }

    /// 返回规范化星区。
    #[must_use]
    pub fn normalized_sector(&self) -> &str {
        &self.normalized_sector
    }

    /// 判断星区是否已分类。
    #[must_use]
    pub const fn sector_classified(&self) -> bool {
        self.sector_classified
    }

    /// 返回来源覆盖率。
    #[must_use]
    pub const fn coverage(&self) -> RatePpm {
        self.coverage
    }

    /// 返回经济流量代理值。
    #[must_use]
    pub const fn economic_flow_proxy(&self) -> u64 {
        self.economic_flow_proxy
    }

    /// 返回资产代理值。
    #[must_use]
    pub const fn asset_proxy(&self) -> u64 {
        self.asset_proxy
    }

    /// 判断市场是否可读。
    #[must_use]
    pub const fn readable(&self) -> bool {
        self.readable
    }

    /// 判断经济是否活动。
    #[must_use]
    pub const fn active_economy(&self) -> bool {
        self.active_economy
    }

    /// 返回来源市场的 generation。
    #[must_use]
    pub const fn market_generation(&self) -> u64 {
        self.market_generation
    }

    /// 判断是否存在显式替换证据。
    #[must_use]
    pub const fn replacement_evidence(&self) -> bool {
        self.replacement_evidence
    }
}

/// 独立跟踪公司市场的存在性维度。
#[derive(Clone, Copy, Debug, Deserialize, Eq, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MarketExistence {
    /// 在完整观察窗口内持续存在。
    Present,
    /// 暂时缺失，但尚未确认永久移除。
    MissingCandidate,
    /// 完整缺失窗口已确认墓碑。
    TombstoneConfirmed,
    /// 已墓碑化的外部身份重新出现。
    RebirthCandidate,
    /// 市场身份已被替换。
    Replaced,
}

impl MarketExistence {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Present => "PRESENT",
            Self::MissingCandidate => "MISSING_CANDIDATE",
            Self::TombstoneConfirmed => "TOMBSTONE_CONFIRMED",
            Self::RebirthCandidate => "REBIRTH_CANDIDATE",
            Self::Replaced => "REPLACED",
        }
    }
}

/// 独立跟踪观察质量。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ObservationQuality {
    /// 必需字段可读，且覆盖率充分。
    Valid,
    /// 数据可用但不完整，或未知证据降低了置信度。
    Degraded,
    /// 最后观察早于新鲜度窗口。
    Stale,
    /// 必需字段或哈希无效。
    Invalid,
}

impl ObservationQuality {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Valid => "VALID",
            Self::Degraded => "DEGRADED",
            Self::Stale => "STALE",
            Self::Invalid => "INVALID",
        }
    }
}

/// 独立跟踪历史成熟度。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum HistoryMaturity {
    /// 尚无成熟历史可用。
    ColdStart,
    /// 已有部分有效历史窗口。
    PartialHistory,
    /// 已达到配置的成熟历史窗口。
    Mature,
}

impl HistoryMaturity {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::ColdStart => "COLD_START",
            Self::PartialHistory => "PARTIAL_HISTORY",
            Self::Mature => "MATURE",
        }
    }
}

/// 独立跟踪所有权复核维度。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum OwnershipReview {
    /// 当前没有进行中的所有权复核。
    None,
    /// 所有权发生变化，并冻结等待处理。
    Review,
    /// 稳定的所有权复核窗口已经完成。
    Resolved,
}

impl OwnershipReview {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::None => "NONE",
            Self::Review => "REVIEW",
            Self::Resolved => "RESOLVED",
        }
    }
}

/// 独立跟踪标的状态。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum InstrumentLifecycle {
    /// 阻塞条件清除后处于活动或合格状态。
    Active,
    /// 已暂停，但尚未进入最终结算路径。
    Suspended,
    /// 正在退市复核，不能正常交易。
    DelistPending,
    /// 生命周期结算已经完成。
    Settled,
}

impl InstrumentLifecycle {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Active => "ACTIVE",
            Self::Suspended => "SUSPENDED",
            Self::DelistPending => "DELIST_PENDING",
            Self::Settled => "SETTLED",
        }
    }
}

/// 阻止授予更宽松公司写入能力的稳定原因。
#[derive(Clone, Copy, Debug, Deserialize, Eq, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompanyLifecycleBlockerV1 {
    /// 至少一个覆盖市场属于玩家。
    PlayerOwnedMarket,
    /// 至少一个覆盖市场为隐藏、临时或仅剧情市场。
    NonPublicMarket,
    /// 至少一个来源产业仍未分类。
    UnclassifiedIndustry,
    /// 尚未达到完整观察窗口。
    InsufficientCompleteWindow,
    /// 尚未达到经济流量阈值。
    InsufficientEconomicFlow,
    /// 尚未达到资产代理阈值。
    InsufficientAssetProxy,
    /// 尚未达到星区覆盖率阈值。
    InsufficientSectorCoverage,
    /// 观察质量不是有效状态。
    QualityNotValid,
    /// 历史成熟度尚未达到成熟。
    HistoryNotMature,
    /// 所有权复核仍在进行。
    OwnershipReview,
    /// 市场缺失或已过期。
    MarketMissing,
    /// 标的已暂停。
    InstrumentSuspended,
    /// 标的等待退市。
    DelistPending,
    /// 标的已经结算。
    Settled,
}

impl CompanyLifecycleBlockerV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::PlayerOwnedMarket => "PLAYER_OWNED_MARKET",
            Self::NonPublicMarket => "NON_PUBLIC_MARKET",
            Self::UnclassifiedIndustry => "UNCLASSIFIED_INDUSTRY",
            Self::InsufficientCompleteWindow => "INSUFFICIENT_COMPLETE_WINDOW",
            Self::InsufficientEconomicFlow => "INSUFFICIENT_ECONOMIC_FLOW",
            Self::InsufficientAssetProxy => "INSUFFICIENT_ASSET_PROXY",
            Self::InsufficientSectorCoverage => "INSUFFICIENT_SECTOR_COVERAGE",
            Self::QualityNotValid => "QUALITY_NOT_VALID",
            Self::HistoryNotMature => "HISTORY_NOT_MATURE",
            Self::OwnershipReview => "OWNERSHIP_REVIEW",
            Self::MarketMissing => "MARKET_MISSING",
            Self::InstrumentSuspended => "INSTRUMENT_SUSPENDED",
            Self::DelistPending => "DELIST_PENDING",
            Self::Settled => "SETTLED",
        }
    }
}

/// 生命周期事件附带的稳定原因。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompanyLifecycleReasonCodeV1 {
    /// 新公司候选已经登记。
    CompanyRegistered,
    /// 公司达到上市资格。
    CompanyListed,
    /// 非终态观察证据已改变。
    ObservationUpdated,
    /// 观察质量下降。
    QualityDegraded,
    /// 历史成熟度提高。
    HistoryAdvanced,
    /// 所有权复核开始。
    OwnershipReviewStarted,
    /// 所有权复核已处理。
    OwnershipReviewResolved,
    /// 缺失市场进入候选状态。
    MarketMissingCandidate,
    /// 市场墓碑已确认。
    MarketTombstoneConfirmed,
    /// 已进入墓碑状态的市场重新出现。
    MarketRebirthCandidate,
    /// 市场重生已确认。
    MarketRebirthConfirmed,
    /// 市场身份已被替换。
    MarketReplaced,
    /// 环境基线已重置。
    EnvironmentReset,
    /// 标的暂停。
    InstrumentSuspended,
    /// 退市复核已开始。
    DelistReviewStarted,
    /// 标的已结算。
    InstrumentSettled,
    /// 策略哈希已改变。
    PolicyChanged,
    /// 已结算市场重新出现并被忽略。
    SettledMarketIgnored,
    /// 幂等键冲突。
    IdempotencyConflict,
    /// 本地校验拒绝了观察或命令。
    InvalidObservation,
}

impl CompanyLifecycleReasonCodeV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::CompanyRegistered => "COMPANY_REGISTERED",
            Self::CompanyListed => "COMPANY_LISTED",
            Self::ObservationUpdated => "OBSERVATION_UPDATED",
            Self::QualityDegraded => "QUALITY_DEGRADED",
            Self::HistoryAdvanced => "HISTORY_ADVANCED",
            Self::OwnershipReviewStarted => "OWNERSHIP_REVIEW_STARTED",
            Self::OwnershipReviewResolved => "OWNERSHIP_REVIEW_RESOLVED",
            Self::MarketMissingCandidate => "MARKET_MISSING_CANDIDATE",
            Self::MarketTombstoneConfirmed => "MARKET_TOMBSTONE_CONFIRMED",
            Self::MarketRebirthCandidate => "MARKET_REBIRTH_CANDIDATE",
            Self::MarketRebirthConfirmed => "MARKET_REBIRTH_CONFIRMED",
            Self::MarketReplaced => "MARKET_REPLACED",
            Self::EnvironmentReset => "ENVIRONMENT_RESET",
            Self::InstrumentSuspended => "INSTRUMENT_SUSPENDED",
            Self::DelistReviewStarted => "DELIST_REVIEW_STARTED",
            Self::InstrumentSettled => "INSTRUMENT_SETTLED",
            Self::PolicyChanged => "POLICY_CHANGED",
            Self::SettledMarketIgnored => "SETTLED_MARKET_IGNORED",
            Self::IdempotencyConflict => "IDEMPOTENCY_CONFLICT",
            Self::InvalidObservation => "INVALID_OBSERVATION",
        }
    }
}

/// 不可变公司生命周期状态带有独立 dimensions 且确定性证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyLifecycleStateV1 {
    identity: CompanyIdentityV1,
    market_existence: MarketExistence,
    observation_quality: ObservationQuality,
    history_maturity: HistoryMaturity,
    ownership_review: OwnershipReview,
    instrument_lifecycle: InstrumentLifecycle,
    listed: bool,
    lifecycle_version: u64,
    valid_observation_windows: u32,
    consecutive_complete_present_scans: u32,
    consecutive_complete_missing_scans: u32,
    consecutive_rebirth_scans: u32,
    consecutive_ownership_stable_scans: u32,
    consecutive_below_delist_scans: u32,
    last_valid_observation_game_day: i64,
    last_source_observation_hash: Option<String>,
    market_fingerprint_set_hash: String,
    ownership_evidence_hash: String,
    coverage: RatePpm,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    covered_market_ids: Vec<String>,
    market_observations: Vec<CompanyMarketObservationV1>,
    missing_market_ids: Vec<String>,
    blockers: Vec<CompanyLifecycleBlockerV1>,
    policy_hash: String,
    state_hash: String,
}

impl CompanyLifecycleStateV1 {
    /// 创建一个完整生命周期状态且 计算其 规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        identity: CompanyIdentityV1,
        market_existence: MarketExistence,
        observation_quality: ObservationQuality,
        history_maturity: HistoryMaturity,
        ownership_review: OwnershipReview,
        instrument_lifecycle: InstrumentLifecycle,
        listed: bool,
        lifecycle_version: u64,
        valid_observation_windows: u32,
        consecutive_complete_present_scans: u32,
        consecutive_complete_missing_scans: u32,
        consecutive_rebirth_scans: u32,
        consecutive_ownership_stable_scans: u32,
        consecutive_below_delist_scans: u32,
        last_valid_observation_game_day: i64,
        last_source_observation_hash: Option<String>,
        market_fingerprint_set_hash: String,
        ownership_evidence_hash: String,
        coverage: RatePpm,
        economic_flow_proxy: u64,
        asset_proxy: u64,
        covered_market_ids: Vec<String>,
        market_observations: Vec<CompanyMarketObservationV1>,
        missing_market_ids: Vec<String>,
        blockers: Vec<CompanyLifecycleBlockerV1>,
        policy_hash: String,
    ) -> Result<Self, CompanyError> {
        if last_valid_observation_game_day < -1 {
            return Err(CompanyError::new(
                "lastValidObservationGameDay must be at least -1",
            ));
        }
        require_java_long(lifecycle_version, "lifecycleVersion")?;
        require_java_int(valid_observation_windows, "validObservationWindows")?;
        require_java_int(
            consecutive_complete_present_scans,
            "consecutiveCompletePresentScans",
        )?;
        require_java_int(
            consecutive_complete_missing_scans,
            "consecutiveCompleteMissingScans",
        )?;
        require_java_int(consecutive_rebirth_scans, "consecutiveRebirthScans")?;
        require_java_int(
            consecutive_ownership_stable_scans,
            "consecutiveOwnershipStableScans",
        )?;
        require_java_int(
            consecutive_below_delist_scans,
            "consecutiveBelowDelistScans",
        )?;
        require_java_long(economic_flow_proxy, "economicFlowProxy")?;
        require_java_long(asset_proxy, "assetProxy")?;
        if covered_market_ids.is_empty() {
            return Err(CompanyError::new(
                "company lifecycle state requires covered markets",
            ));
        }
        let mut covered = BTreeSet::new();
        for market_id in covered_market_ids {
            covered.insert(require_identifier(market_id, "marketId", 128)?);
        }
        let covered_market_ids: Vec<String> = covered.into_iter().collect();
        let mut observations = market_observations;
        observations.sort_by(|left, right| left.market_id.cmp(&right.market_id));
        let observed_ids: BTreeSet<String> = observations
            .iter()
            .map(|observation| observation.market_id.clone())
            .collect();
        if observed_ids.len() != observations.len()
            || observed_ids != covered_market_ids.iter().cloned().collect::<BTreeSet<_>>()
        {
            return Err(CompanyError::new(
                "covered markets must match market observations",
            ));
        }
        let mut missing = BTreeSet::new();
        for market_id in missing_market_ids {
            let market_id = require_identifier(market_id, "missingMarketId", 128)?;
            if !covered_market_ids.contains(&market_id) {
                return Err(CompanyError::new("missing market evidence must be covered"));
            }
            missing.insert(market_id);
        }
        let missing_market_ids: Vec<String> = missing.into_iter().collect();
        let mut blockers = blockers;
        blockers.sort_by(|left, right| left.persisted_name().cmp(right.persisted_name()));
        blockers.dedup();
        if listed && !blockers.is_empty() {
            return Err(CompanyError::new(
                "listed company cannot carry lifecycle blockers",
            ));
        }
        let last_source_observation_hash = last_source_observation_hash
            .map(|value| require_hash(value, "lastSourceObservationHash"))
            .transpose()?;
        let mut state = Self {
            identity,
            market_existence,
            observation_quality,
            history_maturity,
            ownership_review,
            instrument_lifecycle,
            listed,
            lifecycle_version,
            valid_observation_windows,
            consecutive_complete_present_scans,
            consecutive_complete_missing_scans,
            consecutive_rebirth_scans,
            consecutive_ownership_stable_scans,
            consecutive_below_delist_scans,
            last_valid_observation_game_day,
            last_source_observation_hash,
            market_fingerprint_set_hash: require_hash(
                market_fingerprint_set_hash,
                "marketFingerprintSetHash",
            )?,
            ownership_evidence_hash: require_hash(
                ownership_evidence_hash,
                "ownershipEvidenceHash",
            )?,
            coverage,
            economic_flow_proxy,
            asset_proxy,
            covered_market_ids,
            market_observations: observations,
            missing_market_ids,
            blockers,
            policy_hash: require_hash(policy_hash, "policyHash")?,
            state_hash: String::new(),
        };
        state.state_hash = state.compute_state_hash()?;
        Ok(state)
    }

    /// 返回公司身份。
    #[must_use]
    pub const fn identity(&self) -> &CompanyIdentityV1 {
        &self.identity
    }

    /// 返回规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回市场 existence 维度。
    #[must_use]
    pub const fn market_existence(&self) -> MarketExistence {
        self.market_existence
    }

    /// 返回观察质量维度。
    #[must_use]
    pub const fn observation_quality(&self) -> ObservationQuality {
        self.observation_quality
    }

    /// 返回历史成熟度维度。
    #[must_use]
    pub const fn history_maturity(&self) -> HistoryMaturity {
        self.history_maturity
    }

    /// 返回所有权复核维度。
    #[must_use]
    pub const fn ownership_review(&self) -> OwnershipReview {
        self.ownership_review
    }

    /// 返回标的状态。
    #[must_use]
    pub const fn instrument_lifecycle(&self) -> InstrumentLifecycle {
        self.instrument_lifecycle
    }

    /// 返回生命周期 blockers 在稳定订单。
    #[must_use]
    pub fn blockers(&self) -> &[CompanyLifecycleBlockerV1] {
        &self.blockers
    }

    /// 返回 covered 市场身份在稳定订单。
    #[must_use]
    pub fn covered_market_ids(&self) -> &[String] {
        &self.covered_market_ids
    }

    /// 返回市场 observations 在稳定订单。
    #[must_use]
    pub fn market_observations(&self) -> &[CompanyMarketObservationV1] {
        &self.market_observations
    }

    /// 返回普通交易/上市资格状态。
    #[must_use]
    pub const fn listed(&self) -> bool {
        self.listed
    }

    /// 返回已提交生命周期版本。
    #[must_use]
    pub const fn lifecycle_version(&self) -> u64 {
        self.lifecycle_version
    }

    /// 返回累计有效观察窗口数。
    #[must_use]
    pub const fn valid_observation_windows(&self) -> u32 {
        self.valid_observation_windows
    }

    /// 返回连续完整存在扫描数。
    #[must_use]
    pub const fn consecutive_complete_present_scans(&self) -> u32 {
        self.consecutive_complete_present_scans
    }

    /// 返回连续完整缺失扫描数。
    #[must_use]
    pub const fn consecutive_complete_missing_scans(&self) -> u32 {
        self.consecutive_complete_missing_scans
    }

    /// 返回连续重生日扫描数。
    #[must_use]
    pub const fn consecutive_rebirth_scans(&self) -> u32 {
        self.consecutive_rebirth_scans
    }

    /// 返回连续稳定所有权扫描数。
    #[must_use]
    pub const fn consecutive_ownership_stable_scans(&self) -> u32 {
        self.consecutive_ownership_stable_scans
    }

    /// 返回连续低于退市覆盖阈值扫描数。
    #[must_use]
    pub const fn consecutive_below_delist_scans(&self) -> u32 {
        self.consecutive_below_delist_scans
    }

    /// 返回最后一个有效观察游戏日；无样本时为 `-1`。
    #[must_use]
    pub const fn last_valid_observation_game_day(&self) -> i64 {
        self.last_valid_observation_game_day
    }

    /// 返回最后一个有效观察来源哈希。
    #[must_use]
    pub fn last_source_observation_hash(&self) -> Option<&str> {
        self.last_source_observation_hash.as_deref()
    }

    /// 返回覆盖市场指纹集哈希。
    #[must_use]
    pub fn market_fingerprint_set_hash(&self) -> &str {
        &self.market_fingerprint_set_hash
    }

    /// 返回所有权证据哈希。
    #[must_use]
    pub fn ownership_evidence_hash(&self) -> &str {
        &self.ownership_evidence_hash
    }

    /// 返回聚合覆盖率。
    #[must_use]
    pub const fn coverage(&self) -> RatePpm {
        self.coverage
    }

    /// 返回聚合经济流量代理。
    #[must_use]
    pub const fn economic_flow_proxy(&self) -> u64 {
        self.economic_flow_proxy
    }

    /// 返回聚合资产代理。
    #[must_use]
    pub const fn asset_proxy(&self) -> u64 {
        self.asset_proxy
    }

    /// 返回固定市场来源聚合出的经济流量代理。
    ///
    /// 生命周期状态里的 `economic_flow_proxy` 是供估值、股息和数据采集消费的总额；
    /// 本方法只汇总固定市场观察，供移动经营上限和只读诊断使用，不参与上市资格计算。
    #[must_use]
    pub fn fixed_economic_flow_proxy(&self) -> u64 {
        self.market_observations
            .iter()
            .filter(|observation| observation.eligible_for_default_company_aggregation())
            .fold(0_u64, |sum, observation| {
                sum.saturating_add(observation.economic_flow_proxy())
            })
    }

    /// 返回固定市场来源聚合出的资产代理。
    #[must_use]
    pub fn fixed_asset_proxy(&self) -> u64 {
        self.market_observations
            .iter()
            .filter(|observation| observation.eligible_for_default_company_aggregation())
            .fold(0_u64, |sum, observation| {
                sum.saturating_add(observation.asset_proxy())
            })
    }

    /// 返回总额中由平滑移动经营贡献的经济流量部分。
    #[must_use]
    pub fn mobile_economic_flow_proxy(&self) -> u64 {
        self.economic_flow_proxy
            .saturating_sub(self.fixed_economic_flow_proxy())
    }

    /// 返回总额中由平滑移动经营贡献的资产部分。
    #[must_use]
    pub fn mobile_asset_proxy(&self) -> u64 {
        self.asset_proxy.saturating_sub(self.fixed_asset_proxy())
    }

    /// 返回最近完整扫描缺失的已覆盖市场。
    #[must_use]
    pub fn missing_market_ids(&self) -> &[String] {
        &self.missing_market_ids
    }

    /// 返回生成该状态时使用的策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 重新计算规范状态哈希。
    pub fn recompute_state_hash(&self) -> Result<String, CompanyError> {
        self.compute_state_hash()
    }

    fn compute_state_hash(&self) -> Result<String, CompanyError> {
        let mut writer = writer("COMPANY_LIFECYCLE_STATE_V1")?;
        hash_text(&mut writer, self.identity.company_id())?;
        hash_text(&mut writer, self.identity.aggregation_kind.persisted_name())?;
        hash_text(&mut writer, self.identity.faction_id())?;
        hash_text(&mut writer, self.identity.normalized_sector())?;
        hash_optional(&mut writer, self.identity.independent_market_id())?;
        hash_text(&mut writer, &self.identity.generation.to_string())?;
        hash_text(&mut writer, self.identity.display_name_key())?;
        hash_text(&mut writer, self.market_existence.persisted_name())?;
        hash_text(&mut writer, self.observation_quality.persisted_name())?;
        hash_text(&mut writer, self.history_maturity.persisted_name())?;
        hash_text(&mut writer, self.ownership_review.persisted_name())?;
        hash_text(&mut writer, self.instrument_lifecycle.persisted_name())?;
        hash_text(&mut writer, &self.listed.to_string())?;
        hash_text(&mut writer, &self.lifecycle_version.to_string())?;
        hash_text(&mut writer, &self.valid_observation_windows.to_string())?;
        hash_text(
            &mut writer,
            &self.consecutive_complete_present_scans.to_string(),
        )?;
        hash_text(
            &mut writer,
            &self.consecutive_complete_missing_scans.to_string(),
        )?;
        hash_text(&mut writer, &self.consecutive_rebirth_scans.to_string())?;
        hash_text(
            &mut writer,
            &self.consecutive_ownership_stable_scans.to_string(),
        )?;
        hash_text(
            &mut writer,
            &self.consecutive_below_delist_scans.to_string(),
        )?;
        hash_text(
            &mut writer,
            &self.last_valid_observation_game_day.to_string(),
        )?;
        hash_optional(&mut writer, self.last_source_observation_hash.as_deref())?;
        hash_text(&mut writer, &self.market_fingerprint_set_hash)?;
        hash_text(&mut writer, &self.ownership_evidence_hash)?;
        hash_text(&mut writer, &self.coverage.ppm().to_string())?;
        hash_text(&mut writer, &self.economic_flow_proxy.to_string())?;
        hash_text(&mut writer, &self.asset_proxy.to_string())?;
        hash_strings(&mut writer, &self.covered_market_ids)?;
        hash_text(&mut writer, &self.market_observations.len().to_string())?;
        for observation in &self.market_observations {
            hash_text(&mut writer, &observation.market_id)?;
            hash_text(&mut writer, &observation.market_instance_id)?;
            hash_text(&mut writer, &observation.market_fingerprint_hash)?;
            hash_optional(&mut writer, observation.owner_faction_id.as_deref())?;
            hash_text(&mut writer, observation.ownership.persisted_name())?;
            hash_text(&mut writer, observation.visibility.persisted_name())?;
            hash_text(&mut writer, &observation.normalized_sector)?;
            hash_text(&mut writer, &observation.sector_classified.to_string())?;
            hash_text(&mut writer, &observation.coverage.ppm().to_string())?;
            hash_text(&mut writer, &observation.economic_flow_proxy.to_string())?;
            hash_text(&mut writer, &observation.asset_proxy.to_string())?;
            hash_text(&mut writer, &observation.readable.to_string())?;
            hash_text(&mut writer, &observation.active_economy.to_string())?;
            hash_text(&mut writer, &observation.market_generation.to_string())?;
            hash_text(&mut writer, &observation.replacement_evidence.to_string())?;
        }
        hash_strings(&mut writer, &self.missing_market_ids)?;
        hash_text(&mut writer, &self.blockers.len().to_string())?;
        for blocker in &self.blockers {
            hash_text(&mut writer, blocker.persisted_name())?;
        }
        hash_text(&mut writer, &self.policy_hash)?;
        Ok(writer.finish_hex())
    }
}

/// 不可变仅追加公司生命周期事件。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyLifecycleEventV1 {
    event_id: Arc<str>,
    idempotency_key: Arc<str>,
    company_id: Arc<str>,
    before_state: Option<Arc<CompanyLifecycleStateV1>>,
    after_state: Arc<CompanyLifecycleStateV1>,
    game_day: u64,
    source_observation_hash: Arc<str>,
    reason_code: CompanyLifecycleReasonCodeV1,
    policy_hash: Arc<str>,
    event_hash: Arc<str>,
}

impl CompanyLifecycleEventV1 {
    /// 创建一个事件且 计算其 规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        event_id: String,
        idempotency_key: String,
        company_id: String,
        before_state: Option<CompanyLifecycleStateV1>,
        after_state: CompanyLifecycleStateV1,
        game_day: u64,
        source_observation_hash: String,
        reason_code: CompanyLifecycleReasonCodeV1,
        policy_hash: String,
    ) -> Result<Self, CompanyError> {
        Self::new_shared(
            event_id,
            idempotency_key,
            company_id,
            before_state.map(Arc::new),
            Arc::new(after_state),
            game_day,
            source_observation_hash,
            reason_code,
            policy_hash,
        )
    }

    /// 使用已共享的状态引用构造事件；仅由本 crate 的 owner 与可信解码器调用。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new_shared(
        event_id: String,
        idempotency_key: String,
        company_id: String,
        before_state: Option<Arc<CompanyLifecycleStateV1>>,
        after_state: Arc<CompanyLifecycleStateV1>,
        game_day: u64,
        source_observation_hash: String,
        reason_code: CompanyLifecycleReasonCodeV1,
        policy_hash: String,
    ) -> Result<Self, CompanyError> {
        let event_id = Arc::<str>::from(require_identifier(event_id, "eventId", 160)?);
        let idempotency_key =
            Arc::<str>::from(require_identifier(idempotency_key, "idempotencyKey", 160)?);
        let company_id = Arc::<str>::from(require_identifier(company_id, "companyId", 128)?);
        if company_id.as_ref() != after_state.identity().company_id()
            || before_state
                .as_ref()
                .is_some_and(|state| state.identity().company_id() != company_id.as_ref())
        {
            return Err(CompanyError::new(
                "lifecycle event state company identity does not close",
            ));
        }
        let policy_hash = Arc::<str>::from(require_hash(policy_hash, "policyHash")?);
        if policy_hash.as_ref() != after_state.policy_hash() {
            return Err(CompanyError::new(
                "lifecycle event policy hash does not close",
            ));
        }
        let source_observation_hash = Arc::<str>::from(require_hash(
            source_observation_hash,
            "sourceObservationHash",
        )?);
        require_java_long(game_day, "gameDay")?;
        let mut event = Self {
            event_id,
            idempotency_key,
            company_id,
            before_state,
            after_state,
            game_day,
            source_observation_hash,
            reason_code,
            policy_hash,
            event_hash: Arc::from(""),
        };
        event.event_hash = Arc::from(event.compute_event_hash()?);
        Ok(event)
    }

    /// 返回事件身份。
    #[must_use]
    pub fn event_id(&self) -> &str {
        self.event_id.as_ref()
    }

    /// 返回事件幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        self.idempotency_key.as_ref()
    }

    /// 返回 affected 公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        self.company_id.as_ref()
    }

    /// 返回可选先前状态。
    #[must_use]
    pub fn before_state(&self) -> Option<&CompanyLifecycleStateV1> {
        self.before_state.as_deref()
    }

    /// 返回已提交变更后状态。
    #[must_use]
    pub fn after_state(&self) -> &CompanyLifecycleStateV1 {
        self.after_state.as_ref()
    }

    /// 返回事件游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回来源观察哈希。
    #[must_use]
    pub fn source_observation_hash(&self) -> &str {
        self.source_observation_hash.as_ref()
    }

    /// 返回生命周期原因。
    #[must_use]
    pub const fn reason_code(&self) -> CompanyLifecycleReasonCodeV1 {
        self.reason_code
    }

    /// 返回策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        self.policy_hash.as_ref()
    }

    /// 返回规范事件哈希。
    #[must_use]
    pub fn event_hash(&self) -> &str {
        self.event_hash.as_ref()
    }

    /// 把事件内的历史状态登记到统一共享表，避免同一状态被重复持有。
    pub(crate) fn collect_shared_states(
        &self,
        states: &mut BTreeMap<String, Arc<CompanyLifecycleStateV1>>,
    ) {
        if let Some(before) = self.before_state.as_ref() {
            states
                .entry(before.state_hash.clone())
                .or_insert_with(|| Arc::clone(before));
        }
        states
            .entry(self.after_state.state_hash.clone())
            .or_insert_with(|| Arc::clone(&self.after_state));
    }

    /// 把事件状态指针重绑到统一共享表中的同一实例。
    pub(crate) fn rebind_shared_states(
        &mut self,
        states: &BTreeMap<String, Arc<CompanyLifecycleStateV1>>,
    ) -> Result<(), CompanyError> {
        if let Some(state) = self.before_state.as_ref() {
            self.before_state =
                Some(Arc::clone(states.get(&state.state_hash).ok_or_else(
                    || CompanyError::new("event before state share is missing"),
                )?));
        }
        self.after_state = Arc::clone(
            states
                .get(&self.after_state.state_hash)
                .ok_or_else(|| CompanyError::new("event after state share is missing"))?,
        );
        Ok(())
    }

    /// 重新计算规范事件哈希。
    pub fn recompute_event_hash(&self) -> Result<String, CompanyError> {
        self.compute_event_hash()
    }

    fn compute_event_hash(&self) -> Result<String, CompanyError> {
        let mut writer = writer("COMPANY_LIFECYCLE_EVENT_V1")?;
        hash_text(&mut writer, &self.event_id)?;
        hash_text(&mut writer, &self.idempotency_key)?;
        hash_text(&mut writer, &self.company_id)?;
        match &self.before_state {
            Some(state) => {
                hash_text(&mut writer, "some")?;
                hash_text(&mut writer, state.state_hash())?;
            }
            None => hash_text(&mut writer, "none")?,
        }
        hash_text(&mut writer, self.after_state.state_hash())?;
        hash_text(&mut writer, &self.game_day.to_string())?;
        hash_text(&mut writer, &self.source_observation_hash)?;
        hash_text(&mut writer, self.reason_code.persisted_name())?;
        hash_text(&mut writer, &self.policy_hash)?;
        Ok(writer.finish_hex())
    }
}

/// Completeness 状态的一个观察 scan。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompanyScanStatus {
    /// 枚举和必需字段已成功完成。
    Complete,
    /// 可用于诊断，但不能用于最终迁移。
    Partial,
    /// 已中止，且不得修改生命周期权威。
    Aborted,
}

impl CompanyScanStatus {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Complete => "COMPLETE",
            Self::Partial => "PARTIAL",
            Self::Aborted => "ABORTED",
        }
    }
}

/// 不可变规范化观察批次。
#[derive(Clone, Debug)]
pub struct CompanyObservationBatchV1 {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: u64,
    game_day: u64,
    scan_status: CompanyScanStatus,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: u64,
    source_observation_hash: String,
    observations: Vec<CompanyMarketObservationV1>,
    hash_observations: Option<Vec<CompanyMarketObservationV1>>,
    deletion_evidence_market_ids: Vec<String>,
    batch_hash: String,
}

impl PartialEq for CompanyObservationBatchV1 {
    fn eq(&self, other: &Self) -> bool {
        self.scan_id == other.scan_id
            && self.idempotency_key == other.idempotency_key
            && self.capture_sequence == other.capture_sequence
            && self.game_day == other.game_day
            && self.scan_status == other.scan_status
            && self.adapter_enabled == other.adapter_enabled
            && self.baseline_ready == other.baseline_ready
            && self.environment_generation == other.environment_generation
            && self.source_observation_hash == other.source_observation_hash
            && self.observations == other.observations
            && self.deletion_evidence_market_ids == other.deletion_evidence_market_ids
    }
}

impl Eq for CompanyObservationBatchV1 {}

impl CompanyObservationBatchV1 {
    /// 创建批次带有规范市场 ordering 用于 hashing。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        scan_id: String,
        idempotency_key: String,
        capture_sequence: u64,
        game_day: u64,
        scan_status: CompanyScanStatus,
        adapter_enabled: bool,
        baseline_ready: bool,
        environment_generation: u64,
        source_observation_hash: String,
        observations: Vec<CompanyMarketObservationV1>,
        deletion_evidence_market_ids: Vec<String>,
    ) -> Result<Self, CompanyError> {
        Self::new_internal(
            scan_id,
            idempotency_key,
            capture_sequence,
            game_day,
            scan_status,
            adapter_enabled,
            baseline_ready,
            environment_generation,
            source_observation_hash,
            observations,
            deletion_evidence_market_ids,
            false,
        )
    }

    /// 创建批次, optionally preserving serialized 观察订单用于旧版哈希
    /// verification.
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_preserved_order(
        scan_id: String,
        idempotency_key: String,
        capture_sequence: u64,
        game_day: u64,
        scan_status: CompanyScanStatus,
        adapter_enabled: bool,
        baseline_ready: bool,
        environment_generation: u64,
        source_observation_hash: String,
        observations: Vec<CompanyMarketObservationV1>,
        deletion_evidence_market_ids: Vec<String>,
        preserve_input_order_for_hash: bool,
    ) -> Result<Self, CompanyError> {
        Self::new_internal(
            scan_id,
            idempotency_key,
            capture_sequence,
            game_day,
            scan_status,
            adapter_enabled,
            baseline_ready,
            environment_generation,
            source_observation_hash,
            observations,
            deletion_evidence_market_ids,
            preserve_input_order_for_hash,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn new_internal(
        scan_id: String,
        idempotency_key: String,
        capture_sequence: u64,
        game_day: u64,
        scan_status: CompanyScanStatus,
        adapter_enabled: bool,
        baseline_ready: bool,
        environment_generation: u64,
        source_observation_hash: String,
        mut observations: Vec<CompanyMarketObservationV1>,
        deletion_evidence_market_ids: Vec<String>,
        preserve_input_order_for_hash: bool,
    ) -> Result<Self, CompanyError> {
        let scan_id = require_identifier(scan_id, "scanId", 128)?;
        let idempotency_key = require_identifier(idempotency_key, "idempotencyKey", 128)?;
        let source_observation_hash =
            require_hash(source_observation_hash, "sourceObservationHash")?;
        require_java_long(capture_sequence, "captureSequence")?;
        require_java_long(game_day, "gameDay")?;
        require_java_long(environment_generation, "environmentGeneration")?;
        let mut market_instances = BTreeSet::new();
        for observation in &observations {
            if !market_instances.insert(observation.market_instance_id.clone()) {
                return Err(CompanyError::new(
                    "company observation batch has duplicate market instance IDs",
                ));
            }
        }
        let hash_observations = preserve_input_order_for_hash.then(|| observations.clone());
        observations.sort_by(|left, right| {
            left.market_id
                .cmp(&right.market_id)
                .then_with(|| left.market_instance_id.cmp(&right.market_instance_id))
        });
        let mut deletion_ids = BTreeSet::new();
        for market_id in deletion_evidence_market_ids {
            deletion_ids.insert(require_identifier(market_id, "deletionMarketId", 128)?);
        }
        let deletion_evidence_market_ids: Vec<String> = deletion_ids.into_iter().collect();
        let mut batch = Self {
            scan_id,
            idempotency_key,
            capture_sequence,
            game_day,
            scan_status,
            adapter_enabled,
            baseline_ready,
            environment_generation,
            source_observation_hash,
            observations,
            hash_observations,
            deletion_evidence_market_ids,
            batch_hash: String::new(),
        };
        batch.batch_hash = batch.compute_batch_hash()?;
        Ok(batch)
    }

    /// 返回稳定 scan 身份。
    #[must_use]
    pub fn scan_id(&self) -> &str {
        &self.scan_id
    }

    /// 返回稳定幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回相同-日 capture 序列。
    #[must_use]
    pub const fn capture_sequence(&self) -> u64 {
        self.capture_sequence
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回 scan completeness。
    #[must_use]
    pub const fn scan_status(&self) -> CompanyScanStatus {
        self.scan_status
    }

    /// 判断来源 adapter 曾 enabled。
    #[must_use]
    pub const fn adapter_enabled(&self) -> bool {
        self.adapter_enabled
    }

    /// 判断 baseline 曾就绪。
    #[must_use]
    pub const fn baseline_ready(&self) -> bool {
        self.baseline_ready
    }

    /// 返回 environment 代。
    #[must_use]
    pub const fn environment_generation(&self) -> u64 {
        self.environment_generation
    }

    /// 返回 raw 证据哈希。
    #[must_use]
    pub fn source_observation_hash(&self) -> &str {
        &self.source_observation_hash
    }

    /// 按规范 market-instance 顺序返回观察记录。
    #[must_use]
    pub fn observations(&self) -> &[CompanyMarketObservationV1] {
        &self.observations
    }

    /// 返回用于批次哈希复核与精确重编码的持久化观测顺序。
    #[must_use]
    pub fn source_observations_for_persistence(&self) -> &[CompanyMarketObservationV1] {
        self.hash_observations
            .as_deref()
            .unwrap_or(self.observations.as_slice())
    }

    /// 返回 deletion-证据市场身份在稳定订单。
    #[must_use]
    pub fn deletion_evidence_market_ids(&self) -> &[String] {
        &self.deletion_evidence_market_ids
    }

    /// 返回规范批次哈希。
    #[must_use]
    pub fn batch_hash(&self) -> &str {
        &self.batch_hash
    }

    /// 重新计算规范批次哈希。
    pub fn recompute_batch_hash(&self) -> Result<String, CompanyError> {
        self.compute_batch_hash()
    }

    fn compute_batch_hash(&self) -> Result<String, CompanyError> {
        let mut writer = writer("COMPANY_OBSERVATION_BATCH_V1")?;
        hash_text(&mut writer, &self.scan_id)?;
        hash_text(&mut writer, &self.idempotency_key)?;
        hash_text(&mut writer, &self.capture_sequence.to_string())?;
        hash_text(&mut writer, &self.game_day.to_string())?;
        hash_text(&mut writer, self.scan_status.persisted_name())?;
        hash_text(&mut writer, &self.adapter_enabled.to_string())?;
        hash_text(&mut writer, &self.baseline_ready.to_string())?;
        hash_text(&mut writer, &self.environment_generation.to_string())?;
        hash_text(&mut writer, &self.source_observation_hash)?;
        let observations = self
            .hash_observations
            .as_deref()
            .unwrap_or(self.observations.as_slice());
        hash_market_observations(&mut writer, observations)?;
        hash_strings(&mut writer, &self.deletion_evidence_market_ids)?;
        Ok(writer.finish_hex())
    }
}

/// 不可变幂等记录用于一个已提交观察批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyLifecycleBatchRecordV1 {
    batch: CompanyObservationBatchV1,
    batch_hash: String,
    policy_hash: String,
    events: Vec<CompanyLifecycleEventV1>,
    record_hash: String,
}

impl CompanyLifecycleBatchRecordV1 {
    /// 创建一个已提交批次记录。
    pub fn new(
        batch: CompanyObservationBatchV1,
        policy_hash: String,
        events: Vec<CompanyLifecycleEventV1>,
    ) -> Result<Self, CompanyError> {
        let policy_hash = require_hash(policy_hash, "policyHash")?;
        let mut event_hashes = BTreeSet::new();
        for event in &events {
            if !event_hashes.insert(event.event_hash.clone()) {
                return Err(CompanyError::new(
                    "batch record contains duplicate lifecycle events",
                ));
            }
        }
        let mut record = Self {
            batch_hash: batch.batch_hash.clone(),
            batch,
            policy_hash,
            events,
            record_hash: String::new(),
        };
        record.record_hash = record.compute_record_hash()?;
        Ok(record)
    }

    pub(crate) fn from_prevalidated_parts(
        batch: CompanyObservationBatchV1,
        policy_hash: String,
        events: Vec<CompanyLifecycleEventV1>,
        record_hash: String,
    ) -> Self {
        let batch_hash = batch.batch_hash().to_owned();
        Self {
            batch,
            batch_hash,
            policy_hash,
            events,
            record_hash,
        }
    }

    /// 返回观察批次。
    #[must_use]
    pub const fn batch(&self) -> &CompanyObservationBatchV1 {
        &self.batch
    }

    /// 返回规范批次哈希。
    #[must_use]
    pub fn batch_hash(&self) -> &str {
        &self.batch_hash
    }

    /// 返回生命周期策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回事件在 append 订单。
    #[must_use]
    pub fn events(&self) -> &[CompanyLifecycleEventV1] {
        &self.events
    }

    /// 返回规范记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 重新计算规范记录哈希。
    pub fn recompute_record_hash(&self) -> Result<String, CompanyError> {
        self.compute_record_hash()
    }

    fn compute_record_hash(&self) -> Result<String, CompanyError> {
        let mut writer = writer("COMPANY_LIFECYCLE_BATCH_RECORD_V1")?;
        hash_text(&mut writer, &self.batch_hash)?;
        hash_text(&mut writer, &self.policy_hash)?;
        hash_text(&mut writer, &self.events.len().to_string())?;
        for event in &self.events {
            hash_text(&mut writer, event.event_hash())?;
        }
        Ok(writer.finish_hex())
    }
}

/// 不可变规范快照的公司生命周期 kernel。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyLifecycleSnapshotV1 {
    states: Vec<CompanyLifecycleStateV1>,
    events: Vec<CompanyLifecycleEventV1>,
    batches: Vec<CompanyLifecycleBatchRecordV1>,
    environment_generation: i64,
    state_hash: String,
}

impl CompanyLifecycleSnapshotV1 {
    /// 创建一个规范生命周期快照。
    pub fn new(
        mut states: Vec<CompanyLifecycleStateV1>,
        events: Vec<CompanyLifecycleEventV1>,
        mut batches: Vec<CompanyLifecycleBatchRecordV1>,
        environment_generation: i64,
    ) -> Result<Self, CompanyError> {
        if environment_generation < -1 {
            return Err(CompanyError::new(
                "environmentGeneration must be at least -1",
            ));
        }
        states.sort_by(|left, right| left.identity.company_id.cmp(&right.identity.company_id));
        let mut company_ids = BTreeSet::new();
        for state in &states {
            if !company_ids.insert(state.identity.company_id.as_str()) {
                return Err(CompanyError::new(
                    "snapshot contains duplicate company states",
                ));
            }
        }
        let mut event_ids = BTreeSet::new();
        for event in &events {
            if !event_ids.insert(event.event_id()) || !company_ids.contains(event.company_id()) {
                return Err(CompanyError::new(
                    "snapshot lifecycle event closure is invalid",
                ));
            }
        }
        let mut batch_keys = BTreeSet::new();
        for batch in &batches {
            if !batch_keys.insert(batch.batch.idempotency_key.as_str()) {
                return Err(CompanyError::new(
                    "snapshot contains duplicate observation batches",
                ));
            }
            for event in &batch.events {
                if !event_ids.contains(event.event_id()) {
                    return Err(CompanyError::new(
                        "batch event is missing from snapshot events",
                    ));
                }
            }
        }
        batches.sort_by(|left, right| left.batch.idempotency_key.cmp(&right.batch.idempotency_key));
        let mut snapshot = Self {
            states,
            events,
            batches,
            environment_generation,
            state_hash: String::new(),
        };
        snapshot.state_hash = snapshot.compute_state_hash()?;
        Ok(snapshot)
    }

    /// 从 owner 已逐项验证的部件构造快照，复用增量维护的摘要而不再全量重扫历史。
    pub(crate) const fn from_prevalidated_parts(
        states: Vec<CompanyLifecycleStateV1>,
        events: Vec<CompanyLifecycleEventV1>,
        batches: Vec<CompanyLifecycleBatchRecordV1>,
        environment_generation: i64,
        state_hash: String,
    ) -> Self {
        Self {
            states,
            events,
            batches,
            environment_generation,
            state_hash,
        }
    }

    /// 创建空 快照。
    pub fn empty() -> Result<Self, CompanyError> {
        Self::new(Vec::new(), Vec::new(), Vec::new(), -1)
    }

    /// 返回 states 有序由公司身份。
    #[must_use]
    pub fn states(&self) -> &[CompanyLifecycleStateV1] {
        &self.states
    }

    /// 返回事件在 提交订单。
    #[must_use]
    pub fn events(&self) -> &[CompanyLifecycleEventV1] {
        &self.events
    }

    /// 返回批次记录有序由 幂等键。
    #[must_use]
    pub fn batches(&self) -> &[CompanyLifecycleBatchRecordV1] {
        &self.batches
    }

    /// 返回 environment 代。
    #[must_use]
    pub const fn environment_generation(&self) -> i64 {
        self.environment_generation
    }

    /// 返回规范快照哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 重新计算规范快照哈希。
    pub fn recompute_state_hash(&self) -> Result<String, CompanyError> {
        self.compute_state_hash()
    }

    fn compute_state_hash(&self) -> Result<String, CompanyError> {
        // V2 只把事件链与批次集合摘要写入快照头；完整事件和批次仍原样持久化，
        // 但每日提交不再按历史长度重扫尾部明细。旧 V1 快照在解码时原地迁移。
        let mut writer = writer("COMPANY_LIFECYCLE_SNAPSHOT_V2")?;
        hash_text(&mut writer, &self.environment_generation.to_string())?;
        hash_text(&mut writer, &self.states.len().to_string())?;
        for state in &self.states {
            hash_text(&mut writer, state.state_hash())?;
        }
        hash_text(&mut writer, &self.events.len().to_string())?;
        let event_log_hash = fold_company_lifecycle_log(
            COMPANY_LIFECYCLE_EVENT_LOG_DOMAIN,
            self.events.iter().map(CompanyLifecycleEventV1::event_hash),
        )?;
        hash_text(&mut writer, &event_log_hash)?;
        hash_text(&mut writer, &self.batches.len().to_string())?;
        let batch_log_hash = fold_company_lifecycle_batch_log(
            self.batches
                .iter()
                .map(CompanyLifecycleBatchRecordV1::record_hash),
        )?;
        hash_text(&mut writer, &batch_log_hash)?;
        Ok(writer.finish_hex())
    }

    fn compute_legacy_state_hash(&self) -> Result<String, CompanyError> {
        let mut writer = writer("COMPANY_LIFECYCLE_SNAPSHOT_V1")?;
        hash_text(&mut writer, &self.environment_generation.to_string())?;
        hash_text(&mut writer, &self.states.len().to_string())?;
        for state in &self.states {
            hash_text(&mut writer, state.state_hash())?;
        }
        hash_text(&mut writer, &self.events.len().to_string())?;
        for event in &self.events {
            hash_text(&mut writer, event.event_hash())?;
        }
        hash_text(&mut writer, &self.batches.len().to_string())?;
        for batch in &self.batches {
            hash_text(&mut writer, batch.record_hash())?;
        }
        Ok(writer.finish_hex())
    }
}

const MAX_CANONICAL_BYTES: usize = 96 * 1024 * 1024;
/// 公司生命周期快照当前写出的规范编码版本。
///
/// 版本 1 同时承载过旧 V1 哈希与 0.9.44 的 V2 哈希；版本 2 起明确只对应 V2 哈希。
const COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION: u32 = 2;
const LEGACY_COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION: u32 = 1;

/// 编码一个精确规范公司生命周期快照。
pub fn encode_company_lifecycle_snapshot(
    snapshot: &CompanyLifecycleSnapshotV1,
) -> Result<String, CompanyError> {
    encode_company_lifecycle_snapshot_with_event_order(snapshot, false)
}

/// 解码, reconstructs, 且验证一个规范公司生命周期快照。
pub fn decode_company_lifecycle_snapshot(
    source: &str,
) -> Result<CompanyLifecycleSnapshotV1, CompanyError> {
    decode_company_lifecycle_snapshot_with_state_hash_candidates(source).map(|value| value.0)
}

pub(crate) fn decode_company_lifecycle_snapshot_with_state_hash_candidates(
    source: &str,
) -> Result<(CompanyLifecycleSnapshotV1, Vec<String>, bool), CompanyError> {
    check_canonical_size(source)?;
    let document: SnapshotJson = serde_json::from_str(source).map_err(|failure| {
        CompanyError::new(format!("company snapshot decoding failed: {failure}"))
    })?;
    let stored_state_hash = document.state_hash.clone();
    let canonical_encoding_version = document.canonical_encoding_version;
    let (snapshot, hash_candidates, requires_canonical_rewrite) =
        decode_company_lifecycle_document_with_state_hash_candidates(&document)?;
    let canonical = encode_company_lifecycle_snapshot_with_event_order_and_hash(
        &snapshot,
        false,
        &stored_state_hash,
        canonical_encoding_version,
    )?;
    let legacy_sorted = encode_company_lifecycle_snapshot_with_event_order_and_hash(
        &snapshot,
        true,
        &stored_state_hash,
        canonical_encoding_version,
    )?;
    if canonical != source && legacy_sorted != source {
        return Err(CompanyError::new(
            "company snapshot hash or canonical JSON mismatch",
        ));
    }
    Ok((snapshot, hash_candidates, requires_canonical_rewrite))
}

/// 把公司生命周期快照编码为版本化二进制快照。
pub fn encode_company_lifecycle_snapshot_binary(
    snapshot: &CompanyLifecycleSnapshotV1,
) -> Result<Vec<u8>, CompanyError> {
    let document = compact_snapshot_binary_document(snapshot)?;
    encode_binary_snapshot(
        BinarySnapshotKind::CompanyLifecycle,
        &document,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        CompanyError::new(format!(
            "company lifecycle binary encoding failed: {failure}"
        ))
    })
}

/// 将生命周期历史编码为共享池 DTO；仅改变存储布局，不改变任何规范哈希。
struct CompactSnapshotEncoder<'a> {
    states: Vec<&'a CompanyLifecycleStateV1>,
    state_indices: BTreeMap<String, u32>,
    observations: Vec<CompanyMarketObservationJson>,
    observation_indices: BTreeMap<String, u32>,
}

impl<'a> CompactSnapshotEncoder<'a> {
    fn new() -> Self {
        Self {
            states: Vec::new(),
            state_indices: BTreeMap::new(),
            observations: Vec::new(),
            observation_indices: BTreeMap::new(),
        }
    }

    fn intern_observation(
        &mut self,
        observation: &CompanyMarketObservationV1,
    ) -> Result<u32, CompanyError> {
        let key = market_observation_pool_key(observation)?;
        if let Some(index) = self.observation_indices.get(&key) {
            return Ok(*index);
        }
        let index = u32::try_from(self.observations.len())
            .map_err(|_| CompanyError::new("company observation pool exceeds u32"))?;
        self.observations
            .push(CompanyMarketObservationJson::from(observation));
        self.observation_indices.insert(key, index);
        Ok(index)
    }

    fn intern_state(&mut self, state: &'a CompanyLifecycleStateV1) -> Result<u32, CompanyError> {
        if let Some(index) = self.state_indices.get(&state.state_hash) {
            let existing = self
                .states
                .get(
                    usize::try_from(*index)
                        .map_err(|_| CompanyError::new("company state pool index exceeds usize"))?,
                )
                .ok_or_else(|| CompanyError::new("company state pool index is missing"))?;
            if *existing != state {
                return Err(CompanyError::new(
                    "company state pool hash collision or mismatch",
                ));
            }
            return Ok(*index);
        }
        let index = u32::try_from(self.states.len())
            .map_err(|_| CompanyError::new("company state pool exceeds u32"))?;
        self.states.push(state);
        self.state_indices.insert(state.state_hash.clone(), index);
        Ok(index)
    }

    fn compact_state(
        &mut self,
        state: &'a CompanyLifecycleStateV1,
    ) -> Result<CompactStateBinaryJson, CompanyError> {
        let mut market_observation_indices = Vec::with_capacity(state.market_observations.len());
        for observation in &state.market_observations {
            market_observation_indices.push(self.intern_observation(observation)?);
        }
        Ok(CompactStateBinaryJson {
            identity: CompanyIdentityJson::from(&state.identity).into(),
            market_existence: state.market_existence,
            observation_quality: state.observation_quality,
            history_maturity: state.history_maturity,
            ownership_review: state.ownership_review,
            instrument_lifecycle: state.instrument_lifecycle,
            listed: state.listed,
            lifecycle_version: state.lifecycle_version,
            valid_observation_windows: state.valid_observation_windows,
            consecutive_complete_present_scans: state.consecutive_complete_present_scans,
            consecutive_complete_missing_scans: state.consecutive_complete_missing_scans,
            consecutive_rebirth_scans: state.consecutive_rebirth_scans,
            consecutive_ownership_stable_scans: state.consecutive_ownership_stable_scans,
            consecutive_below_delist_scans: state.consecutive_below_delist_scans,
            last_valid_observation_game_day: state.last_valid_observation_game_day,
            last_source_observation_hash: state.last_source_observation_hash.clone(),
            market_fingerprint_set_hash: state.market_fingerprint_set_hash.clone(),
            ownership_evidence_hash: state.ownership_evidence_hash.clone(),
            coverage: state.coverage,
            economic_flow_proxy: state.economic_flow_proxy,
            asset_proxy: state.asset_proxy,
            covered_market_ids: state.covered_market_ids.clone(),
            market_observation_indices,
            missing_market_ids: state.missing_market_ids.clone(),
            blockers: state.blockers.clone(),
            policy_hash: state.policy_hash.clone(),
            state_hash: state.state_hash.clone(),
        })
    }

    fn compact_event(
        &mut self,
        event: &'a CompanyLifecycleEventV1,
    ) -> Result<CompactEventBinaryJson, CompanyError> {
        let before_state_index = event
            .before_state()
            .map(|state| self.intern_state(state))
            .transpose()?;
        let after_state_index = self.intern_state(event.after_state())?;
        Ok(CompactEventBinaryJson {
            event_id: event.event_id().to_owned(),
            idempotency_key: event.idempotency_key().to_owned(),
            company_id: event.company_id().to_owned(),
            before_state_index,
            after_state_index,
            game_day: event.game_day,
            source_observation_hash: event.source_observation_hash().to_owned(),
            reason_code: event.reason_code,
            policy_hash: event.policy_hash().to_owned(),
            event_hash: event.event_hash().to_owned(),
        })
    }

    fn compact_batch(
        &mut self,
        record: &CompanyLifecycleBatchRecordV1,
    ) -> Result<CompactBatchRecordJson, CompanyError> {
        let batch = &record.batch;
        let mut observation_indices =
            Vec::with_capacity(batch.source_observations_for_persistence().len());
        for observation in batch.source_observations_for_persistence() {
            observation_indices.push(self.intern_observation(observation)?);
        }
        Ok(CompactBatchRecordJson {
            batch: CompactObservationBatchJson {
                scan_id: batch.scan_id.clone(),
                idempotency_key: batch.idempotency_key.clone(),
                capture_sequence: batch.capture_sequence,
                game_day: batch.game_day,
                scan_status: batch.scan_status,
                adapter_enabled: batch.adapter_enabled,
                baseline_ready: batch.baseline_ready,
                environment_generation: batch.environment_generation,
                source_observation_hash: batch.source_observation_hash.clone(),
                observation_indices,
                deletion_evidence_market_ids: batch.deletion_evidence_market_ids.clone(),
            },
            policy_hash: record.policy_hash.clone(),
            event_ids: record
                .events
                .iter()
                .map(|event| event.event_id().to_owned())
                .collect(),
            batch_hash: record.batch_hash.clone(),
            record_hash: record.record_hash.clone(),
        })
    }
}

fn compact_snapshot_binary_document(
    snapshot: &CompanyLifecycleSnapshotV1,
) -> Result<CompactSnapshotBinaryJson, CompanyError> {
    let mut encoder = CompactSnapshotEncoder::new();
    let mut current_state_indices = Vec::with_capacity(snapshot.states.len());
    for state in &snapshot.states {
        current_state_indices.push(encoder.intern_state(state)?);
    }
    let mut events = Vec::with_capacity(snapshot.events.len());
    for event in &snapshot.events {
        events.push(encoder.compact_event(event)?);
    }
    let mut batches = Vec::with_capacity(snapshot.batches.len());
    for batch in &snapshot.batches {
        batches.push(encoder.compact_batch(batch)?);
    }
    let states = std::mem::take(&mut encoder.states);
    let mut state_pool = Vec::with_capacity(states.len());
    for state in states {
        state_pool.push(encoder.compact_state(state)?);
    }
    Ok(CompactSnapshotBinaryJson {
        storage_encoding_version: COMPANY_LIFECYCLE_STORAGE_ENCODING_VERSION_V2,
        schema_version: 1,
        canonical_encoding_version: COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION,
        environment_generation: snapshot.environment_generation,
        state_pool,
        current_state_indices,
        observation_pool: encoder.observations,
        events,
        batches,
        state_hash: snapshot.state_hash.clone(),
    })
}

/// 生成观察池稳定键；标识符禁止控制字符，因此单元分隔符不会产生字段歧义。
fn market_observation_pool_key(
    observation: &CompanyMarketObservationV1,
) -> Result<String, CompanyError> {
    let mut key = String::with_capacity(256);
    push_pool_key_part(&mut key, &observation.market_id);
    push_pool_key_part(&mut key, &observation.market_instance_id);
    push_pool_key_part(&mut key, &observation.market_fingerprint_hash);
    match &observation.owner_faction_id {
        Some(value) => {
            key.push('1');
            push_pool_key_part(&mut key, value);
        }
        None => key.push('0'),
    }
    key.push('|');
    push_pool_key_part(&mut key, observation.ownership.persisted_name());
    push_pool_key_part(&mut key, observation.visibility.persisted_name());
    push_pool_key_part(&mut key, &observation.normalized_sector);
    key.push(if observation.sector_classified {
        '1'
    } else {
        '0'
    });
    write!(
        &mut key,
        "|{}|{}|{}|",
        observation.coverage.ppm(),
        observation.economic_flow_proxy,
        observation.asset_proxy
    )
    .map_err(|_| CompanyError::new("company observation pool key encoding failed"))?;
    key.push(if observation.readable { '1' } else { '0' });
    key.push(if observation.active_economy { '1' } else { '0' });
    write!(
        &mut key,
        "|{}|{}",
        observation.market_generation,
        u8::from(observation.replacement_evidence)
    )
    .map_err(|_| CompanyError::new("company observation pool key encoding failed"))?;
    Ok(key)
}

fn push_pool_key_part(key: &mut String, value: &str) {
    let _ = write!(key, "{}:{}|", value.len(), value);
}

/// 严格解码版本化二进制公司生命周期快照。
pub fn decode_company_lifecycle_snapshot_binary(
    source: &[u8],
) -> Result<CompanyLifecycleSnapshotV1, CompanyError> {
    decode_company_lifecycle_snapshot_binary_with_state_hash_candidates(source).map(|value| value.0)
}

/// 解码版本化二进制公司生命周期快照，并返回哈希候选与规范重写标记。
///
/// 返回值依次为迁移后的快照、已验证的当前/历史哈希候选、源文档是否需要按新编码重写。
/// 候选列表首项始终是当前 V2 哈希；旧格式校验通过时追加其原始 V1 哈希，供上层 committed
/// 快照按旧组合规则复核。旧格式在内存中完成迁移，但绝不把未经重算的存档字符串当候选。
pub fn decode_company_lifecycle_snapshot_binary_with_state_hash_candidates(
    source: &[u8],
) -> Result<(CompanyLifecycleSnapshotV1, Vec<String>, bool), CompanyError> {
    if let Ok(document) = decode_binary_snapshot::<CompactSnapshotBinaryJson>(
        BinarySnapshotKind::CompanyLifecycle,
        source,
        MAX_CANONICAL_BYTES,
    ) {
        if document.storage_encoding_version == COMPANY_LIFECYCLE_STORAGE_ENCODING_VERSION_V2 {
            return decode_compact_company_lifecycle_binary(document, source);
        }
    }
    let document: SnapshotBinaryJson = decode_binary_snapshot(
        BinarySnapshotKind::CompanyLifecycle,
        source,
        MAX_CANONICAL_BYTES,
    )
    .map_err(|failure| {
        CompanyError::new(format!(
            "company lifecycle binary decoding failed: {failure}"
        ))
    })?;
    let document = document.into_json();
    let (snapshot, candidates, _) =
        decode_company_lifecycle_document_with_state_hash_candidates(&document)?;
    Ok((snapshot, candidates, true))
}

fn decode_compact_company_lifecycle_binary(
    document: CompactSnapshotBinaryJson,
    source: &[u8],
) -> Result<(CompanyLifecycleSnapshotV1, Vec<String>, bool), CompanyError> {
    if document.storage_encoding_version != COMPANY_LIFECYCLE_STORAGE_ENCODING_VERSION_V2
        || document.schema_version != 1
        || document.canonical_encoding_version != COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION
    {
        return Err(CompanyError::new(
            "company lifecycle compact storage version mismatch",
        ));
    }
    let observations = document
        .observation_pool
        .iter()
        .map(rebuild_observation)
        .collect::<Result<Vec<_>, _>>()?;
    let mut observation_keys = BTreeSet::new();
    for observation in &observations {
        if !observation_keys.insert(market_observation_pool_key(observation)?) {
            return Err(CompanyError::new(
                "company lifecycle observation pool contains duplicates",
            ));
        }
    }
    let mut state_pool = Vec::with_capacity(document.state_pool.len());
    let mut state_hashes = BTreeSet::new();
    for raw in &document.state_pool {
        let state = rebuild_compact_state(raw, &observations)?;
        if !state_hashes.insert(state.state_hash.clone()) {
            return Err(CompanyError::new(
                "company lifecycle state pool contains duplicates",
            ));
        }
        state_pool.push(Arc::new(state));
    }
    let mut current_states = Vec::with_capacity(document.current_state_indices.len());
    let mut current_indices = BTreeSet::new();
    for index in document.current_state_indices {
        if !current_indices.insert(index) {
            return Err(CompanyError::new(
                "company lifecycle snapshot repeats a current state index",
            ));
        }
        current_states.push(
            pooled_value(&state_pool, index, "current company state")?
                .as_ref()
                .clone(),
        );
    }
    let mut events = Vec::with_capacity(document.events.len());
    let mut event_ids = BTreeSet::new();
    for raw in document.events {
        let before_state = raw
            .before_state_index
            .map(|index| {
                pooled_value(&state_pool, index, "company event before state").map(Arc::clone)
            })
            .transpose()?;
        let after_state = Arc::clone(pooled_value(
            &state_pool,
            raw.after_state_index,
            "company event after state",
        )?);
        let event = CompanyLifecycleEventV1::new_shared(
            raw.event_id.clone(),
            raw.idempotency_key,
            raw.company_id,
            before_state,
            after_state,
            raw.game_day,
            raw.source_observation_hash,
            raw.reason_code,
            raw.policy_hash,
        )?;
        if event.event_hash() != raw.event_hash {
            return Err(CompanyError::new("company event hash mismatch"));
        }
        if !event_ids.insert(event.event_id.clone()) {
            return Err(CompanyError::new(
                "company lifecycle compact snapshot contains duplicate events",
            ));
        }
        events.push(event);
    }
    let events_by_id = events
        .iter()
        .map(|event| (event.event_id().to_owned(), event.clone()))
        .collect::<BTreeMap<_, _>>();
    let mut batches = Vec::with_capacity(document.batches.len());
    for raw in document.batches {
        let mut observation_values = Vec::with_capacity(raw.batch.observation_indices.len());
        for index in raw.batch.observation_indices {
            observation_values.push(
                pooled_value(
                    &document.observation_pool,
                    index,
                    "company batch observation",
                )?
                .clone(),
            );
        }
        let observation_batch = CompanyObservationBatchJson {
            scan_id: raw.batch.scan_id,
            idempotency_key: raw.batch.idempotency_key,
            capture_sequence: raw.batch.capture_sequence,
            game_day: raw.batch.game_day,
            scan_status: raw.batch.scan_status,
            adapter_enabled: raw.batch.adapter_enabled,
            baseline_ready: raw.batch.baseline_ready,
            environment_generation: raw.batch.environment_generation,
            source_observation_hash: raw.batch.source_observation_hash,
            observations: observation_values,
            deletion_evidence_market_ids: raw.batch.deletion_evidence_market_ids,
        };
        let mut batch = rebuild_batch(&observation_batch, false)?;
        if batch.batch_hash() != raw.batch_hash {
            batch = rebuild_batch(&observation_batch, true)?;
        }
        if batch.batch_hash() != raw.batch_hash {
            return Err(CompanyError::new("company batch hash mismatch"));
        }
        let record_events = resolve_events(&raw.event_ids, &events_by_id)?;
        let mut record = CompanyLifecycleBatchRecordV1::new(
            batch.clone(),
            raw.policy_hash.clone(),
            record_events,
        )?;
        if record.record_hash() != raw.record_hash {
            record = CompanyLifecycleBatchRecordV1::new(
                batch,
                raw.policy_hash,
                resolve_events_in_commit_order(&raw.event_ids, &events)?,
            )?;
        }
        if record.record_hash() != raw.record_hash {
            return Err(CompanyError::new("company batch record hash mismatch"));
        }
        batches.push(record);
    }
    let snapshot = CompanyLifecycleSnapshotV1::new(
        current_states,
        events,
        batches,
        document.environment_generation,
    )?;
    if snapshot.state_hash != document.state_hash {
        return Err(CompanyError::new("company snapshot hash mismatch"));
    }
    if encode_company_lifecycle_snapshot_binary(&snapshot)? != source {
        return Err(CompanyError::new(
            "company lifecycle compact binary is not canonical",
        ));
    }
    let state_hash = snapshot.state_hash.clone();
    Ok((snapshot, vec![state_hash], false))
}

/// 从观察池引用重建单个生命周期状态，并复核状态摘要。
fn rebuild_compact_state(
    raw: &CompactStateBinaryJson,
    observations: &[CompanyMarketObservationV1],
) -> Result<CompanyLifecycleStateV1, CompanyError> {
    let mut market_observations = Vec::with_capacity(raw.market_observation_indices.len());
    for index in &raw.market_observation_indices {
        market_observations
            .push(pooled_value(observations, *index, "company state observation")?.clone());
    }
    let identity_json: CompanyIdentityJson = raw.identity.clone().into();
    let state = CompanyLifecycleStateV1::new(
        rebuild_identity(&identity_json)?,
        raw.market_existence,
        raw.observation_quality,
        raw.history_maturity,
        raw.ownership_review,
        raw.instrument_lifecycle,
        raw.listed,
        raw.lifecycle_version,
        raw.valid_observation_windows,
        raw.consecutive_complete_present_scans,
        raw.consecutive_complete_missing_scans,
        raw.consecutive_rebirth_scans,
        raw.consecutive_ownership_stable_scans,
        raw.consecutive_below_delist_scans,
        raw.last_valid_observation_game_day,
        raw.last_source_observation_hash.clone(),
        raw.market_fingerprint_set_hash.clone(),
        raw.ownership_evidence_hash.clone(),
        raw.coverage,
        raw.economic_flow_proxy,
        raw.asset_proxy,
        raw.covered_market_ids.clone(),
        market_observations,
        raw.missing_market_ids.clone(),
        raw.blockers.clone(),
        raw.policy_hash.clone(),
    )?;
    if state.state_hash != raw.state_hash {
        return Err(CompanyError::new("company state hash mismatch"));
    }
    Ok(state)
}

/// 读取池中 u32 索引；越界立即失败，不截断或回退。
fn pooled_value<'a, T>(pool: &'a [T], index: u32, label: &str) -> Result<&'a T, CompanyError> {
    let index = usize::try_from(index)
        .map_err(|_| CompanyError::new(format!("{label} index exceeds usize")))?;
    pool.get(index)
        .ok_or_else(|| CompanyError::new(format!("{label} index is out of range")))
}

fn decode_company_lifecycle_document_with_state_hash_candidates(
    document: &SnapshotJson,
) -> Result<(CompanyLifecycleSnapshotV1, Vec<String>, bool), CompanyError> {
    if document.schema_version != 1
        || (document.canonical_encoding_version
            != LEGACY_COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION
            && document.canonical_encoding_version != COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION)
    {
        return Err(CompanyError::new(
            "company snapshot schema version mismatch",
        ));
    }
    let mut states = Vec::with_capacity(document.states.len());
    for state in &document.states {
        states.push(rebuild_state(state)?);
    }
    let mut events = Vec::with_capacity(document.events.len());
    for event in &document.events {
        events.push(rebuild_event(event)?);
    }
    let mut events_by_id = BTreeMap::new();
    for event in &events {
        if events_by_id
            .insert(event.event_id().to_owned(), event.clone())
            .is_some()
        {
            return Err(CompanyError::new(
                "company snapshot contains duplicate lifecycle events",
            ));
        }
    }
    let mut batches = Vec::with_capacity(document.batches.len());
    for record in &document.batches {
        let mut batch = rebuild_batch(&record.batch, false)?;
        if batch.batch_hash() != record.batch_hash {
            batch = rebuild_batch(&record.batch, true)?;
        }
        if batch.batch_hash() != record.batch_hash {
            return Err(CompanyError::new("company batch hash mismatch"));
        }
        let record_events = resolve_events(&record.event_ids, &events_by_id)?;
        let mut rebuilt = CompanyLifecycleBatchRecordV1::new(
            batch.clone(),
            record.policy_hash.clone(),
            record_events,
        )?;
        if rebuilt.record_hash() != record.record_hash {
            rebuilt = CompanyLifecycleBatchRecordV1::new(
                batch,
                record.policy_hash.clone(),
                resolve_events_in_commit_order(&record.event_ids, &events)?,
            )?;
        }
        if rebuilt.record_hash() != record.record_hash {
            return Err(CompanyError::new("company batch record hash mismatch"));
        }
        batches.push(rebuilt);
    }
    let snapshot =
        CompanyLifecycleSnapshotV1::new(states, events, batches, document.environment_generation)?;
    let requires_canonical_rewrite =
        document.canonical_encoding_version != COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION;
    if document.state_hash == snapshot.state_hash {
        let current_state_hash = snapshot.state_hash.clone();
        return Ok((
            snapshot,
            vec![current_state_hash],
            requires_canonical_rewrite,
        ));
    }
    if document.canonical_encoding_version == LEGACY_COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION
        && snapshot.compute_legacy_state_hash()? == document.state_hash
    {
        let current_state_hash = snapshot.state_hash.clone();
        return Ok((
            snapshot,
            vec![current_state_hash, document.state_hash.clone()],
            true,
        ));
    }
    Err(CompanyError::new("company snapshot hash mismatch"))
}

fn encode_company_lifecycle_snapshot_with_event_order(
    snapshot: &CompanyLifecycleSnapshotV1,
    sort_batch_event_ids: bool,
) -> Result<String, CompanyError> {
    encode_company_lifecycle_snapshot_with_event_order_and_hash(
        snapshot,
        sort_batch_event_ids,
        &snapshot.state_hash,
        COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION,
    )
}

fn encode_company_lifecycle_snapshot_with_event_order_and_hash(
    snapshot: &CompanyLifecycleSnapshotV1,
    sort_batch_event_ids: bool,
    state_hash: &str,
    canonical_encoding_version: u32,
) -> Result<String, CompanyError> {
    let document = company_lifecycle_snapshot_document(
        snapshot,
        sort_batch_event_ids,
        state_hash,
        canonical_encoding_version,
    );
    let encoded = serde_json::to_string(&document).map_err(|failure| {
        CompanyError::new(format!("company snapshot encoding failed: {failure}"))
    })?;
    check_canonical_size(&encoded)?;
    Ok(encoded)
}

fn company_lifecycle_snapshot_document(
    snapshot: &CompanyLifecycleSnapshotV1,
    sort_batch_event_ids: bool,
    state_hash: &str,
    canonical_encoding_version: u32,
) -> SnapshotJson {
    let mut document = SnapshotJson {
        schema_version: 1,
        canonical_encoding_version,
        environment_generation: snapshot.environment_generation,
        states: snapshot
            .states
            .iter()
            .map(CompanyLifecycleStateJson::from)
            .collect(),
        events: snapshot
            .events
            .iter()
            .map(CompanyLifecycleEventJson::from)
            .collect(),
        batches: snapshot.batches.iter().map(BatchRecordJson::from).collect(),
        state_hash: state_hash.to_owned(),
    };
    if sort_batch_event_ids {
        for record in &mut document.batches {
            record.event_ids.sort();
        }
    }
    document
}

fn rebuild_identity(raw: &CompanyIdentityJson) -> Result<CompanyIdentityV1, CompanyError> {
    let identity = if let Some(origin) = &raw.catalog_origin {
        if raw.aggregation_kind != CompanyAggregationKindV1::CatalogPortableCompany {
            return Err(CompanyError::new(
                "catalog origin requires catalog portable company",
            ));
        }
        if raw.independent_market_id.is_some() {
            return Err(CompanyError::new(
                "catalog portable company cannot bind an independent market",
            ));
        }
        CompanyIdentityV1::from_catalog(
            CompanyCatalogOriginV1::new(
                origin.source_mod_id.clone(),
                raw.faction_id.clone(),
                origin.category_id.clone(),
                origin.profile_id.clone(),
            )?,
            raw.normalized_sector.clone(),
            raw.generation,
            raw.display_name_key.clone(),
        )?
    } else {
        CompanyIdentityV1::new(
            raw.aggregation_kind,
            raw.faction_id.clone(),
            raw.normalized_sector.clone(),
            raw.independent_market_id.clone(),
            raw.generation,
            raw.display_name_key.clone(),
        )?
    };
    if identity.company_id != raw.company_id {
        return Err(CompanyError::new("company identity hash mismatch"));
    }
    Ok(identity)
}

fn rebuild_observation(
    raw: &CompanyMarketObservationJson,
) -> Result<CompanyMarketObservationV1, CompanyError> {
    CompanyMarketObservationV1::new(
        raw.market_id.clone(),
        raw.market_instance_id.clone(),
        raw.market_fingerprint_hash.clone(),
        raw.owner_faction_id.clone(),
        raw.ownership,
        raw.visibility,
        raw.normalized_sector.clone(),
        raw.sector_classified,
        raw.coverage,
        raw.economic_flow_proxy,
        raw.asset_proxy,
        raw.readable,
        raw.active_economy,
        raw.market_generation,
        raw.replacement_evidence,
    )
}

fn rebuild_state(raw: &CompanyLifecycleStateJson) -> Result<CompanyLifecycleStateV1, CompanyError> {
    let mut observations = Vec::with_capacity(raw.market_observations.len());
    for observation in &raw.market_observations {
        observations.push(rebuild_observation(observation)?);
    }
    let state = CompanyLifecycleStateV1::new(
        rebuild_identity(&raw.identity)?,
        raw.market_existence,
        raw.observation_quality,
        raw.history_maturity,
        raw.ownership_review,
        raw.instrument_lifecycle,
        raw.listed,
        raw.lifecycle_version,
        raw.valid_observation_windows,
        raw.consecutive_complete_present_scans,
        raw.consecutive_complete_missing_scans,
        raw.consecutive_rebirth_scans,
        raw.consecutive_ownership_stable_scans,
        raw.consecutive_below_delist_scans,
        raw.last_valid_observation_game_day,
        raw.last_source_observation_hash.clone(),
        raw.market_fingerprint_set_hash.clone(),
        raw.ownership_evidence_hash.clone(),
        raw.coverage,
        raw.economic_flow_proxy,
        raw.asset_proxy,
        raw.covered_market_ids.clone(),
        observations,
        raw.missing_market_ids.clone(),
        raw.blockers.clone(),
        raw.policy_hash.clone(),
    )?;
    if state.state_hash != raw.state_hash {
        return Err(CompanyError::new("company state hash mismatch"));
    }
    Ok(state)
}

fn rebuild_event(raw: &CompanyLifecycleEventJson) -> Result<CompanyLifecycleEventV1, CompanyError> {
    let before_state = raw.before_state.as_ref().map(rebuild_state).transpose()?;
    let after_state = rebuild_state(&raw.after_state)?;
    let event = CompanyLifecycleEventV1::new(
        raw.event_id.clone(),
        raw.idempotency_key.clone(),
        raw.company_id.clone(),
        before_state,
        after_state,
        raw.game_day,
        raw.source_observation_hash.clone(),
        raw.reason_code,
        raw.policy_hash.clone(),
    )?;
    if event.event_hash() != raw.event_hash {
        return Err(CompanyError::new("company event hash mismatch"));
    }
    Ok(event)
}

fn rebuild_batch(
    raw: &CompanyObservationBatchJson,
    preserve_input_order_for_hash: bool,
) -> Result<CompanyObservationBatchV1, CompanyError> {
    let mut observations = Vec::with_capacity(raw.observations.len());
    for observation in &raw.observations {
        observations.push(rebuild_observation(observation)?);
    }
    CompanyObservationBatchV1::new_with_preserved_order(
        raw.scan_id.clone(),
        raw.idempotency_key.clone(),
        raw.capture_sequence,
        raw.game_day,
        raw.scan_status,
        raw.adapter_enabled,
        raw.baseline_ready,
        raw.environment_generation,
        raw.source_observation_hash.clone(),
        observations,
        raw.deletion_evidence_market_ids.clone(),
        preserve_input_order_for_hash,
    )
}

fn resolve_events(
    event_ids: &[String],
    events_by_id: &BTreeMap<String, CompanyLifecycleEventV1>,
) -> Result<Vec<CompanyLifecycleEventV1>, CompanyError> {
    let mut seen = BTreeSet::new();
    let mut result = Vec::with_capacity(event_ids.len());
    for event_id in event_ids {
        if !seen.insert(event_id) {
            return Err(CompanyError::new(
                "company batch record contains duplicate event identities",
            ));
        }
        let event = events_by_id
            .get(event_id)
            .ok_or_else(|| CompanyError::new("company batch record references an unknown event"))?;
        result.push(event.clone());
    }
    Ok(result)
}

fn resolve_events_in_commit_order(
    event_ids: &[String],
    events: &[CompanyLifecycleEventV1],
) -> Result<Vec<CompanyLifecycleEventV1>, CompanyError> {
    let mut expected = BTreeSet::new();
    for event_id in event_ids {
        if !expected.insert(event_id.as_str()) {
            return Err(CompanyError::new(
                "company batch record contains duplicate event identities",
            ));
        }
    }
    let mut result = Vec::with_capacity(event_ids.len());
    for event in events {
        if expected.remove(event.event_id()) {
            result.push(event.clone());
        }
    }
    if !expected.is_empty() {
        return Err(CompanyError::new(
            "company batch record references an unknown event",
        ));
    }
    Ok(result)
}

fn check_canonical_size(source: &str) -> Result<(), CompanyError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(CompanyError::new(
            "company lifecycle snapshot exceeds the 96 MiB canonical limit",
        ));
    }
    Ok(())
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SnapshotJson {
    schema_version: u32,
    canonical_encoding_version: u32,
    environment_generation: i64,
    states: Vec<CompanyLifecycleStateJson>,
    events: Vec<CompanyLifecycleEventJson>,
    batches: Vec<BatchRecordJson>,
    state_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompanyIdentityJson {
    company_id: String,
    aggregation_kind: CompanyAggregationKindV1,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: u64,
    display_name_key: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    catalog_origin: Option<CompanyCatalogOriginJson>,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompanyCatalogOriginJson {
    source_mod_id: String,
    category_id: String,
    profile_id: String,
}

impl From<&CompanyIdentityV1> for CompanyIdentityJson {
    fn from(value: &CompanyIdentityV1) -> Self {
        Self {
            company_id: value.company_id.clone(),
            aggregation_kind: value.aggregation_kind,
            faction_id: value.faction_id.clone(),
            normalized_sector: value.normalized_sector.clone(),
            independent_market_id: value.independent_market_id.clone(),
            generation: value.generation,
            display_name_key: value.display_name_key.clone(),
            catalog_origin: value
                .catalog_origin
                .as_ref()
                .map(|origin| CompanyCatalogOriginJson {
                    source_mod_id: origin.source_mod_id.clone(),
                    category_id: origin.category_id.clone(),
                    profile_id: origin.profile_id.clone(),
                }),
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompanyMarketObservationJson {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Option<String>,
    ownership: CompanyMarketOwnership,
    visibility: CompanyMarketVisibility,
    normalized_sector: String,
    sector_classified: bool,
    #[serde(
        rename = "coverage_ppm",
        serialize_with = "serialize_rate_ppm",
        deserialize_with = "deserialize_rate_ppm"
    )]
    coverage: RatePpm,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    readable: bool,
    active_economy: bool,
    market_generation: u64,
    replacement_evidence: bool,
}

impl From<&CompanyMarketObservationV1> for CompanyMarketObservationJson {
    fn from(value: &CompanyMarketObservationV1) -> Self {
        Self {
            market_id: value.market_id.clone(),
            market_instance_id: value.market_instance_id.clone(),
            market_fingerprint_hash: value.market_fingerprint_hash.clone(),
            owner_faction_id: value.owner_faction_id.clone(),
            ownership: value.ownership,
            visibility: value.visibility,
            normalized_sector: value.normalized_sector.clone(),
            sector_classified: value.sector_classified,
            coverage: value.coverage,
            economic_flow_proxy: value.economic_flow_proxy,
            asset_proxy: value.asset_proxy,
            readable: value.readable,
            active_economy: value.active_economy,
            market_generation: value.market_generation,
            replacement_evidence: value.replacement_evidence,
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompanyLifecycleStateJson {
    identity: CompanyIdentityJson,
    market_existence: MarketExistence,
    observation_quality: ObservationQuality,
    history_maturity: HistoryMaturity,
    ownership_review: OwnershipReview,
    instrument_lifecycle: InstrumentLifecycle,
    listed: bool,
    lifecycle_version: u64,
    valid_observation_windows: u32,
    consecutive_complete_present_scans: u32,
    consecutive_complete_missing_scans: u32,
    consecutive_rebirth_scans: u32,
    consecutive_ownership_stable_scans: u32,
    consecutive_below_delist_scans: u32,
    last_valid_observation_game_day: i64,
    last_source_observation_hash: Option<String>,
    market_fingerprint_set_hash: String,
    ownership_evidence_hash: String,
    #[serde(
        rename = "coverage_ppm",
        serialize_with = "serialize_rate_ppm",
        deserialize_with = "deserialize_rate_ppm"
    )]
    coverage: RatePpm,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    covered_market_ids: Vec<String>,
    market_observations: Vec<CompanyMarketObservationJson>,
    missing_market_ids: Vec<String>,
    blockers: Vec<CompanyLifecycleBlockerV1>,
    policy_hash: String,
    state_hash: String,
}

impl From<&CompanyLifecycleStateV1> for CompanyLifecycleStateJson {
    fn from(value: &CompanyLifecycleStateV1) -> Self {
        Self {
            identity: CompanyIdentityJson::from(&value.identity),
            market_existence: value.market_existence,
            observation_quality: value.observation_quality,
            history_maturity: value.history_maturity,
            ownership_review: value.ownership_review,
            instrument_lifecycle: value.instrument_lifecycle,
            listed: value.listed,
            lifecycle_version: value.lifecycle_version,
            valid_observation_windows: value.valid_observation_windows,
            consecutive_complete_present_scans: value.consecutive_complete_present_scans,
            consecutive_complete_missing_scans: value.consecutive_complete_missing_scans,
            consecutive_rebirth_scans: value.consecutive_rebirth_scans,
            consecutive_ownership_stable_scans: value.consecutive_ownership_stable_scans,
            consecutive_below_delist_scans: value.consecutive_below_delist_scans,
            last_valid_observation_game_day: value.last_valid_observation_game_day,
            last_source_observation_hash: value.last_source_observation_hash.clone(),
            market_fingerprint_set_hash: value.market_fingerprint_set_hash.clone(),
            ownership_evidence_hash: value.ownership_evidence_hash.clone(),
            coverage: value.coverage,
            economic_flow_proxy: value.economic_flow_proxy,
            asset_proxy: value.asset_proxy,
            covered_market_ids: value.covered_market_ids.clone(),
            market_observations: value
                .market_observations
                .iter()
                .map(CompanyMarketObservationJson::from)
                .collect(),
            missing_market_ids: value.missing_market_ids.clone(),
            blockers: value.blockers.clone(),
            policy_hash: value.policy_hash.clone(),
            state_hash: value.state_hash.clone(),
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompanyLifecycleEventJson {
    event_id: String,
    idempotency_key: String,
    company_id: String,
    before_state: Option<CompanyLifecycleStateJson>,
    after_state: CompanyLifecycleStateJson,
    game_day: u64,
    source_observation_hash: String,
    reason_code: CompanyLifecycleReasonCodeV1,
    policy_hash: String,
    event_hash: String,
}

impl From<&CompanyLifecycleEventV1> for CompanyLifecycleEventJson {
    fn from(value: &CompanyLifecycleEventV1) -> Self {
        Self {
            event_id: value.event_id().to_owned(),
            idempotency_key: value.idempotency_key().to_owned(),
            company_id: value.company_id().to_owned(),
            before_state: value.before_state().map(CompanyLifecycleStateJson::from),
            after_state: CompanyLifecycleStateJson::from(value.after_state()),
            game_day: value.game_day,
            source_observation_hash: value.source_observation_hash().to_owned(),
            reason_code: value.reason_code,
            policy_hash: value.policy_hash().to_owned(),
            event_hash: value.event_hash().to_owned(),
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompanyObservationBatchJson {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: u64,
    game_day: u64,
    scan_status: CompanyScanStatus,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: u64,
    source_observation_hash: String,
    observations: Vec<CompanyMarketObservationJson>,
    deletion_evidence_market_ids: Vec<String>,
}

impl From<&CompanyObservationBatchV1> for CompanyObservationBatchJson {
    fn from(value: &CompanyObservationBatchV1) -> Self {
        Self {
            scan_id: value.scan_id.clone(),
            idempotency_key: value.idempotency_key.clone(),
            capture_sequence: value.capture_sequence,
            game_day: value.game_day,
            scan_status: value.scan_status,
            adapter_enabled: value.adapter_enabled,
            baseline_ready: value.baseline_ready,
            environment_generation: value.environment_generation,
            source_observation_hash: value.source_observation_hash.clone(),
            observations: value
                .hash_observations
                .as_deref()
                .unwrap_or(value.observations.as_slice())
                .iter()
                .map(CompanyMarketObservationJson::from)
                .collect(),
            deletion_evidence_market_ids: value.deletion_evidence_market_ids.clone(),
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct BatchRecordJson {
    batch: CompanyObservationBatchJson,
    policy_hash: String,
    event_ids: Vec<String>,
    batch_hash: String,
    record_hash: String,
}

impl From<&CompanyLifecycleBatchRecordV1> for BatchRecordJson {
    fn from(value: &CompanyLifecycleBatchRecordV1) -> Self {
        Self {
            batch: CompanyObservationBatchJson::from(&value.batch),
            policy_hash: value.policy_hash.clone(),
            event_ids: value
                .events
                .iter()
                .map(|event| event.event_id().to_owned())
                .collect(),
            batch_hash: value.batch_hash.clone(),
            record_hash: value.record_hash.clone(),
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
struct SnapshotBinaryJson {
    schema_version: u32,
    canonical_encoding_version: u32,
    environment_generation: i64,
    states: Vec<CompanyLifecycleStateBinaryJson>,
    events: Vec<CompanyLifecycleEventBinaryJson>,
    batches: Vec<BatchRecordJson>,
    state_hash: String,
}

/// 公司生命周期二进制快照的共享池存储编码版本。
const COMPANY_LIFECYCLE_STORAGE_ENCODING_VERSION_V2: u32 = 2;

/// 以状态池和观察池去重后的公司生命周期二进制快照。
#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompactSnapshotBinaryJson {
    storage_encoding_version: u32,
    schema_version: u32,
    canonical_encoding_version: u32,
    environment_generation: i64,
    state_pool: Vec<CompactStateBinaryJson>,
    current_state_indices: Vec<u32>,
    observation_pool: Vec<CompanyMarketObservationJson>,
    events: Vec<CompactEventBinaryJson>,
    batches: Vec<CompactBatchRecordJson>,
    state_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompactStateBinaryJson {
    identity: CompanyIdentityBinaryJson,
    market_existence: MarketExistence,
    observation_quality: ObservationQuality,
    history_maturity: HistoryMaturity,
    ownership_review: OwnershipReview,
    instrument_lifecycle: InstrumentLifecycle,
    listed: bool,
    lifecycle_version: u64,
    valid_observation_windows: u32,
    consecutive_complete_present_scans: u32,
    consecutive_complete_missing_scans: u32,
    consecutive_rebirth_scans: u32,
    consecutive_ownership_stable_scans: u32,
    consecutive_below_delist_scans: u32,
    last_valid_observation_game_day: i64,
    last_source_observation_hash: Option<String>,
    market_fingerprint_set_hash: String,
    ownership_evidence_hash: String,
    #[serde(
        serialize_with = "serialize_rate_ppm",
        deserialize_with = "deserialize_rate_ppm"
    )]
    coverage: RatePpm,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    covered_market_ids: Vec<String>,
    market_observation_indices: Vec<u32>,
    missing_market_ids: Vec<String>,
    blockers: Vec<CompanyLifecycleBlockerV1>,
    policy_hash: String,
    state_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompactEventBinaryJson {
    event_id: String,
    idempotency_key: String,
    company_id: String,
    before_state_index: Option<u32>,
    after_state_index: u32,
    game_day: u64,
    source_observation_hash: String,
    reason_code: CompanyLifecycleReasonCodeV1,
    policy_hash: String,
    event_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompactBatchRecordJson {
    batch: CompactObservationBatchJson,
    policy_hash: String,
    event_ids: Vec<String>,
    batch_hash: String,
    record_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CompactObservationBatchJson {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: u64,
    game_day: u64,
    scan_status: CompanyScanStatus,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: u64,
    source_observation_hash: String,
    observation_indices: Vec<u32>,
    deletion_evidence_market_ids: Vec<String>,
}

impl From<SnapshotJson> for SnapshotBinaryJson {
    fn from(value: SnapshotJson) -> Self {
        Self {
            schema_version: value.schema_version,
            canonical_encoding_version: value.canonical_encoding_version,
            environment_generation: value.environment_generation,
            states: value.states.into_iter().map(Into::into).collect(),
            events: value.events.into_iter().map(Into::into).collect(),
            batches: value.batches,
            state_hash: value.state_hash,
        }
    }
}

impl SnapshotBinaryJson {
    fn into_json(self) -> SnapshotJson {
        SnapshotJson {
            schema_version: self.schema_version,
            canonical_encoding_version: self.canonical_encoding_version,
            environment_generation: self.environment_generation,
            states: self.states.into_iter().map(Into::into).collect(),
            events: self.events.into_iter().map(Into::into).collect(),
            batches: self.batches,
            state_hash: self.state_hash,
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
struct CompanyIdentityBinaryJson {
    company_id: String,
    aggregation_kind: CompanyAggregationKindV1,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: u64,
    display_name_key: String,
    catalog_origin: Option<CompanyCatalogOriginJson>,
}

impl From<CompanyIdentityJson> for CompanyIdentityBinaryJson {
    fn from(value: CompanyIdentityJson) -> Self {
        Self {
            company_id: value.company_id,
            aggregation_kind: value.aggregation_kind,
            faction_id: value.faction_id,
            normalized_sector: value.normalized_sector,
            independent_market_id: value.independent_market_id,
            generation: value.generation,
            display_name_key: value.display_name_key,
            catalog_origin: value.catalog_origin,
        }
    }
}

impl From<CompanyIdentityBinaryJson> for CompanyIdentityJson {
    fn from(value: CompanyIdentityBinaryJson) -> Self {
        Self {
            company_id: value.company_id,
            aggregation_kind: value.aggregation_kind,
            faction_id: value.faction_id,
            normalized_sector: value.normalized_sector,
            independent_market_id: value.independent_market_id,
            generation: value.generation,
            display_name_key: value.display_name_key,
            catalog_origin: value.catalog_origin,
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
struct CompanyLifecycleStateBinaryJson {
    identity: CompanyIdentityBinaryJson,
    market_existence: MarketExistence,
    observation_quality: ObservationQuality,
    history_maturity: HistoryMaturity,
    ownership_review: OwnershipReview,
    instrument_lifecycle: InstrumentLifecycle,
    listed: bool,
    lifecycle_version: u64,
    valid_observation_windows: u32,
    consecutive_complete_present_scans: u32,
    consecutive_complete_missing_scans: u32,
    consecutive_rebirth_scans: u32,
    consecutive_ownership_stable_scans: u32,
    consecutive_below_delist_scans: u32,
    last_valid_observation_game_day: i64,
    last_source_observation_hash: Option<String>,
    market_fingerprint_set_hash: String,
    ownership_evidence_hash: String,
    #[serde(
        serialize_with = "serialize_rate_ppm",
        deserialize_with = "deserialize_rate_ppm"
    )]
    coverage: RatePpm,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    covered_market_ids: Vec<String>,
    market_observations: Vec<CompanyMarketObservationJson>,
    missing_market_ids: Vec<String>,
    blockers: Vec<CompanyLifecycleBlockerV1>,
    policy_hash: String,
    state_hash: String,
}

impl From<CompanyLifecycleStateJson> for CompanyLifecycleStateBinaryJson {
    fn from(value: CompanyLifecycleStateJson) -> Self {
        Self {
            identity: value.identity.into(),
            market_existence: value.market_existence,
            observation_quality: value.observation_quality,
            history_maturity: value.history_maturity,
            ownership_review: value.ownership_review,
            instrument_lifecycle: value.instrument_lifecycle,
            listed: value.listed,
            lifecycle_version: value.lifecycle_version,
            valid_observation_windows: value.valid_observation_windows,
            consecutive_complete_present_scans: value.consecutive_complete_present_scans,
            consecutive_complete_missing_scans: value.consecutive_complete_missing_scans,
            consecutive_rebirth_scans: value.consecutive_rebirth_scans,
            consecutive_ownership_stable_scans: value.consecutive_ownership_stable_scans,
            consecutive_below_delist_scans: value.consecutive_below_delist_scans,
            last_valid_observation_game_day: value.last_valid_observation_game_day,
            last_source_observation_hash: value.last_source_observation_hash,
            market_fingerprint_set_hash: value.market_fingerprint_set_hash,
            ownership_evidence_hash: value.ownership_evidence_hash,
            coverage: value.coverage,
            economic_flow_proxy: value.economic_flow_proxy,
            asset_proxy: value.asset_proxy,
            covered_market_ids: value.covered_market_ids,
            market_observations: value.market_observations,
            missing_market_ids: value.missing_market_ids,
            blockers: value.blockers,
            policy_hash: value.policy_hash,
            state_hash: value.state_hash,
        }
    }
}

impl From<CompanyLifecycleStateBinaryJson> for CompanyLifecycleStateJson {
    fn from(value: CompanyLifecycleStateBinaryJson) -> Self {
        Self {
            identity: value.identity.into(),
            market_existence: value.market_existence,
            observation_quality: value.observation_quality,
            history_maturity: value.history_maturity,
            ownership_review: value.ownership_review,
            instrument_lifecycle: value.instrument_lifecycle,
            listed: value.listed,
            lifecycle_version: value.lifecycle_version,
            valid_observation_windows: value.valid_observation_windows,
            consecutive_complete_present_scans: value.consecutive_complete_present_scans,
            consecutive_complete_missing_scans: value.consecutive_complete_missing_scans,
            consecutive_rebirth_scans: value.consecutive_rebirth_scans,
            consecutive_ownership_stable_scans: value.consecutive_ownership_stable_scans,
            consecutive_below_delist_scans: value.consecutive_below_delist_scans,
            last_valid_observation_game_day: value.last_valid_observation_game_day,
            last_source_observation_hash: value.last_source_observation_hash,
            market_fingerprint_set_hash: value.market_fingerprint_set_hash,
            ownership_evidence_hash: value.ownership_evidence_hash,
            coverage: value.coverage,
            economic_flow_proxy: value.economic_flow_proxy,
            asset_proxy: value.asset_proxy,
            covered_market_ids: value.covered_market_ids,
            market_observations: value.market_observations,
            missing_market_ids: value.missing_market_ids,
            blockers: value.blockers,
            policy_hash: value.policy_hash,
            state_hash: value.state_hash,
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
struct CompanyLifecycleEventBinaryJson {
    event_id: String,
    idempotency_key: String,
    company_id: String,
    before_state: Option<CompanyLifecycleStateBinaryJson>,
    after_state: CompanyLifecycleStateBinaryJson,
    game_day: u64,
    source_observation_hash: String,
    reason_code: CompanyLifecycleReasonCodeV1,
    policy_hash: String,
    event_hash: String,
}

impl From<CompanyLifecycleEventJson> for CompanyLifecycleEventBinaryJson {
    fn from(value: CompanyLifecycleEventJson) -> Self {
        Self {
            event_id: value.event_id,
            idempotency_key: value.idempotency_key,
            company_id: value.company_id,
            before_state: value.before_state.map(Into::into),
            after_state: value.after_state.into(),
            game_day: value.game_day,
            source_observation_hash: value.source_observation_hash,
            reason_code: value.reason_code,
            policy_hash: value.policy_hash,
            event_hash: value.event_hash,
        }
    }
}

impl From<CompanyLifecycleEventBinaryJson> for CompanyLifecycleEventJson {
    fn from(value: CompanyLifecycleEventBinaryJson) -> Self {
        Self {
            event_id: value.event_id,
            idempotency_key: value.idempotency_key,
            company_id: value.company_id,
            before_state: value.before_state.map(Into::into),
            after_state: value.after_state.into(),
            game_day: value.game_day,
            source_observation_hash: value.source_observation_hash,
            reason_code: value.reason_code,
            policy_hash: value.policy_hash,
            event_hash: value.event_hash,
        }
    }
}

/// 稳定 corporate-契约错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyError {
    message: String,
}

const EMPTY_COMPANY_LIFECYCLE_LOG_HASH: &str =
    "0000000000000000000000000000000000000000000000000000000000000000";
const COMPANY_LIFECYCLE_EVENT_LOG_DOMAIN: &str = "COMPANY_LIFECYCLE_EVENT_LOG_V2";
const COMPANY_LIFECYCLE_BATCH_LOG_DOMAIN: &str = "COMPANY_LIFECYCLE_BATCH_LOG_V2";

fn fold_company_lifecycle_log<'a>(
    domain: &str,
    values: impl IntoIterator<Item = &'a str>,
) -> Result<String, CompanyError> {
    let mut current = EMPTY_COMPANY_LIFECYCLE_LOG_HASH.to_owned();
    for value in values {
        current = extend_company_lifecycle_log(domain, &current, value)?;
    }
    Ok(current)
}

fn extend_company_lifecycle_log(
    domain: &str,
    previous: &str,
    next: &str,
) -> Result<String, CompanyError> {
    let mut writer = writer(domain)?;
    writer
        .hash_reference("previous", previous)
        .and_then(|()| writer.hash_reference("next", next))
        .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    Ok(writer.finish_hex())
}

fn fold_company_lifecycle_batch_log<'a>(
    values: impl IntoIterator<Item = &'a str>,
) -> Result<String, CompanyError> {
    let mut current = EMPTY_COMPANY_LIFECYCLE_LOG_HASH.to_owned();
    for value in values {
        current = xor_company_lifecycle_batch_log(&current, value)?;
    }
    Ok(current)
}

fn xor_company_lifecycle_batch_log(
    current: &str,
    record_hash: &str,
) -> Result<String, CompanyError> {
    let mut writer = writer(COMPANY_LIFECYCLE_BATCH_LOG_DOMAIN)?;
    writer
        .hash_reference("record", record_hash)
        .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    let item = writer.finish_hex();
    let mut output = String::with_capacity(64);
    for (left, right) in current.bytes().zip(item.bytes()) {
        let left = hex_nibble(left)?;
        let right = hex_nibble(right)?;
        output.push(hex_lower(left ^ right));
    }
    Ok(output)
}

fn hex_nibble(value: u8) -> Result<u8, CompanyError> {
    match value {
        b'0'..=b'9' => Ok(value.wrapping_sub(b'0')),
        b'a'..=b'f' => Ok(value.wrapping_sub(b'a').wrapping_add(10)),
        _ => Err(CompanyError::new(
            "company log hash contains non-lowercase hex",
        )),
    }
}

fn hex_lower(value: u8) -> char {
    char::from(if value < 10 {
        b'0'.wrapping_add(value)
    } else {
        b'a'.wrapping_add(value.wrapping_sub(10))
    })
}

fn writer(domain: &str) -> Result<CanonicalWriter, CompanyError> {
    CanonicalWriter::new(domain)
        .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), CompanyError> {
    writer
        .text(value)
        .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))
}

fn hash_optional(writer: &mut CanonicalWriter, value: Option<&str>) -> Result<(), CompanyError> {
    match value {
        Some(value) => {
            hash_text(writer, "some")?;
            hash_text(writer, value)
        }
        None => hash_text(writer, "none"),
    }
}

fn hash_strings(writer: &mut CanonicalWriter, values: &[String]) -> Result<(), CompanyError> {
    hash_text(writer, &values.len().to_string())?;
    for value in values {
        hash_text(writer, value)?;
    }
    Ok(())
}

fn hash_market_observations(
    writer: &mut CanonicalWriter,
    observations: &[CompanyMarketObservationV1],
) -> Result<(), CompanyError> {
    hash_text(writer, &observations.len().to_string())?;
    for observation in observations {
        hash_text(writer, &observation.market_id)?;
        hash_text(writer, &observation.market_instance_id)?;
        hash_text(writer, &observation.market_fingerprint_hash)?;
        hash_optional(writer, observation.owner_faction_id.as_deref())?;
        hash_text(writer, observation.ownership.persisted_name())?;
        hash_text(writer, observation.visibility.persisted_name())?;
        hash_text(writer, &observation.normalized_sector)?;
        hash_text(writer, &observation.sector_classified.to_string())?;
        hash_text(writer, &observation.coverage.ppm().to_string())?;
        hash_text(writer, &observation.economic_flow_proxy.to_string())?;
        hash_text(writer, &observation.asset_proxy.to_string())?;
        hash_text(writer, &observation.readable.to_string())?;
        hash_text(writer, &observation.active_economy.to_string())?;
        hash_text(writer, &observation.market_generation.to_string())?;
        hash_text(writer, &observation.replacement_evidence.to_string())?;
    }
    Ok(())
}

impl CompanyError {
    fn new(message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
        }
    }

    /// 返回诊断消息。
    #[must_use]
    pub fn message(&self) -> &str {
        &self.message
    }
}

impl Display for CompanyError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.message)
    }
}

impl std::error::Error for CompanyError {}

impl From<DomainError> for CompanyError {
    fn from(failure: DomainError) -> Self {
        Self::new(format!("domain validation failed: {failure}"))
    }
}

fn serialize_rate_ppm<S>(value: &RatePpm, serializer: S) -> Result<S::Ok, S::Error>
where
    S: Serializer,
{
    serializer.serialize_i64(value.ppm())
}

fn deserialize_rate_ppm<'de, D>(deserializer: D) -> Result<RatePpm, D::Error>
where
    D: Deserializer<'de>,
{
    let value = i64::deserialize(deserializer)?;
    RatePpm::from_unit_interval(value).map_err(D::Error::custom)
}

fn compute_company_id(
    kind: CompanyAggregationKindV1,
    faction_id: &str,
    normalized_sector: &str,
    independent_market_id: Option<&str>,
) -> Result<String, CompanyError> {
    let mut writer = CanonicalWriter::new(COMPANY_ID_DOMAIN)
        .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    for value in [kind.persisted_name(), faction_id, normalized_sector] {
        writer
            .text(value)
            .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    }
    if let Some(value) = independent_market_id {
        writer
            .text("some")
            .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
        writer
            .text(value)
            .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    } else {
        writer
            .text("none")
            .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    }
    Ok(writer.finish_hex())
}

fn compute_portable_company_id(origin: &CompanyCatalogOriginV1) -> Result<String, CompanyError> {
    let mut writer = CanonicalWriter::new("sxb.company.identity.v1")
        .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    for value in [
        origin.source_mod_id.as_str(),
        origin.faction_id.as_str(),
        origin.category_id.as_str(),
        origin.profile_id.as_str(),
    ] {
        writer
            .text(value)
            .map_err(|failure| CompanyError::new(format!("company hash failed: {failure}")))?;
    }
    Ok(format!("company.v1.{}", writer.finish_hex()))
}

fn category_for_sector(sector: &str) -> &'static str {
    match sector.to_ascii_lowercase().as_str() {
        "agriculture"
        | "aquaculture"
        | "food_production"
        | "consumer_goods"
        | "fleet_services"
        | "crew_services"
        | "commercial_services"
        | "logistics"
        | "population"
        | "civil" => "civil",
        "mining" | "refining" | "energy_processing" | "resources" => "resources",
        "heavy_industry"
        | "defense"
        | "defense_industry"
        | "advanced_materials"
        | "planetary_infrastructure"
        | "industry" => "industry",
        "life_sciences" | "medical_sciences" | "research_services" | "medical_research" => {
            "medical_research"
        }
        _ => "frontier",
    }
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, CompanyError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"_.:-".contains(&byte))
    {
        return Err(CompanyError::new(format!(
            "{label} must be a visible stable identifier"
        )));
    }
    Ok(value)
}

fn require_stable_catalog_text(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, CompanyError> {
    let checked = value.trim().to_owned();
    if checked.is_empty()
        || checked.encode_utf16().count() > maximum_length
        || checked.chars().any(char::is_control)
    {
        return Err(CompanyError::new(format!(
            "{label} must contain 1 to {maximum_length} non-control characters"
        )));
    }
    Ok(checked)
}

fn require_display_key(value: String) -> Result<String, CompanyError> {
    if value.is_empty()
        || value.len() > 192
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"_.-".contains(&byte))
    {
        return Err(CompanyError::new(
            "displayNameKey must be a stable resource key",
        ));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, CompanyError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(CompanyError::new(format!(
            "{label} must be a lower-case SHA-256 hash"
        )));
    }
    Ok(value)
}

fn require_java_long(value: u64, label: &str) -> Result<(), CompanyError> {
    if value > i64::MAX as u64 {
        return Err(CompanyError::new(format!(
            "{label} exceeds the Java signed-long range"
        )));
    }
    Ok(())
}

fn require_java_int(value: u32, label: &str) -> Result<(), CompanyError> {
    if value > i32::MAX as u32 {
        return Err(CompanyError::new(format!(
            "{label} exceeds the Java signed-int range"
        )));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = include_str!("../../../fixtures/company/company-identity-v1.properties");
    const COMPANY_JSON: &str =
        include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");

    fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn observation(
        market_id: &str,
        market_instance_id: &str,
    ) -> Result<CompanyMarketObservationV1, Box<dyn std::error::Error>> {
        Ok(CompanyMarketObservationV1::new(
            market_id.to_owned(),
            market_instance_id.to_owned(),
            "a".repeat(64),
            Some("hegemony".to_owned()),
            CompanyMarketOwnership::Npc,
            CompanyMarketVisibility::Visible,
            "core".to_owned(),
            true,
            RatePpm::from_unit_interval(1_000_000)?,
            1_000,
            2_000,
            true,
            true,
            7,
            true,
        )?)
    }

    #[test]
    fn company_ids_match_java_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let consortium = CompanyIdentityV1::new(
            CompanyAggregationKindV1::FactionSectorConsortium,
            "hegemony".to_owned(),
            "core".to_owned(),
            None,
            3,
            "company.hegemony.core".to_owned(),
        )?;
        assert_eq!(consortium.company_id(), value("ConsortiumCompanyId")?);
        let independent = CompanyIdentityV1::new(
            CompanyAggregationKindV1::IndependentMarketCompany,
            "hegemony".to_owned(),
            "core".to_owned(),
            Some("market-a".to_owned()),
            4,
            "company.hegemony.market-a".to_owned(),
        )?;
        assert_eq!(independent.company_id(), value("IndependentCompanyId")?);
        let catalog_backed = CompanyIdentityV1::from_catalog(
            CompanyCatalogOriginV1::new(
                "vanilla".to_owned(),
                "hegemony".to_owned(),
                "industry".to_owned(),
                "company.hegemony.aurelian_industrial_group".to_owned(),
            )?,
            "heavy_industry".to_owned(),
            5,
            "company.hegemony.industry".to_owned(),
        )?;
        assert_eq!(
            catalog_backed.company_id(),
            value("CatalogPortableCompanyId")?
        );
        Ok(())
    }

    #[test]
    fn observation_aggregation_gate_matches_java() -> Result<(), Box<dyn std::error::Error>> {
        let observation = CompanyMarketObservationV1::new(
            "market-a".to_owned(),
            "sxb-market-a".to_owned(),
            "a".repeat(64),
            Some("hegemony".to_owned()),
            CompanyMarketOwnership::Npc,
            CompanyMarketVisibility::Visible,
            "core".to_owned(),
            true,
            RatePpm::from_unit_interval(750_000)?,
            1_000,
            2_000,
            true,
            true,
            7,
            true,
        )?;
        assert_eq!(
            observation.eligible_for_default_npc_aggregation(),
            value("ObservationEligible")? == "true"
        );
        assert!(observation.eligible_for_default_company_aggregation());
        let player_observation = CompanyMarketObservationV1::new(
            "market-player".to_owned(),
            "sxb-market-player".to_owned(),
            "b".repeat(64),
            Some("player".to_owned()),
            CompanyMarketOwnership::Player,
            CompanyMarketVisibility::Visible,
            "mining".to_owned(),
            true,
            RatePpm::from_unit_interval(1_000_000)?,
            1_000,
            2_000,
            true,
            true,
            1,
            false,
        )?;
        assert!(!player_observation.eligible_for_default_npc_aggregation());
        assert!(player_observation.eligible_for_default_company_aggregation());
        Ok(())
    }

    #[test]
    fn lifecycle_component_hashes_match_legacy_and_snapshot_hash_migrates_v2(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let identity = CompanyIdentityV1::new(
            CompanyAggregationKindV1::FactionSectorConsortium,
            "hegemony".to_owned(),
            "core".to_owned(),
            None,
            3,
            "company.hegemony.core".to_owned(),
        )?;
        let observation = CompanyMarketObservationV1::new(
            "market-a".to_owned(),
            "sxb-market-a".to_owned(),
            "a".repeat(64),
            Some("hegemony".to_owned()),
            CompanyMarketOwnership::Npc,
            CompanyMarketVisibility::Visible,
            "core".to_owned(),
            true,
            RatePpm::from_unit_interval(750_000)?,
            1_000,
            2_000,
            true,
            true,
            7,
            true,
        )?;
        let state = CompanyLifecycleStateV1::new(
            identity.clone(),
            MarketExistence::Present,
            ObservationQuality::Valid,
            HistoryMaturity::PartialHistory,
            OwnershipReview::None,
            InstrumentLifecycle::Active,
            false,
            1,
            1,
            1,
            0,
            0,
            0,
            0,
            7,
            Some("a".repeat(64)),
            "b".repeat(64),
            "c".repeat(64),
            RatePpm::from_unit_interval(750_000)?,
            1_000,
            2_000,
            vec!["market-a".to_owned()],
            vec![observation.clone()],
            Vec::new(),
            Vec::new(),
            "d".repeat(64),
        )?;
        assert_eq!(state.state_hash(), value("StateHash")?);
        assert_eq!(state.recompute_state_hash()?, value("StateHash")?);

        let event = CompanyLifecycleEventV1::new(
            "company-event-a".to_owned(),
            "company-event-key-a".to_owned(),
            identity.company_id().to_owned(),
            None,
            state.clone(),
            7,
            "e".repeat(64),
            CompanyLifecycleReasonCodeV1::CompanyRegistered,
            "d".repeat(64),
        )?;
        assert_eq!(event.event_hash(), value("EventHash")?);
        assert_eq!(event.recompute_event_hash()?, value("EventHash")?);

        let batch = CompanyObservationBatchV1::new(
            "scan-a".to_owned(),
            "company-batch-a".to_owned(),
            1,
            7,
            CompanyScanStatus::Complete,
            true,
            false,
            1,
            "e".repeat(64),
            vec![observation],
            Vec::new(),
        )?;
        let batch_record =
            CompanyLifecycleBatchRecordV1::new(batch.clone(), "d".repeat(64), vec![event.clone()])?;
        let snapshot = CompanyLifecycleSnapshotV1::new(
            vec![state],
            vec![event],
            vec![batch_record.clone()],
            1,
        )?;
        assert_eq!(batch.batch_hash(), value("BatchHash")?);
        assert_eq!(batch_record.record_hash(), value("BatchRecordHash")?);
        let v2_snapshot_hash = "87c8c5920f7d506756b4a1e1081d99f2df364a69a94595285ce843e462ab0bbe";
        let expected_v2_json = COMPANY_JSON
            .replace(
                "\"canonical_encoding_version\":1",
                "\"canonical_encoding_version\":2",
            )
            .replace(value("SnapshotHash")?, v2_snapshot_hash);
        assert_eq!(snapshot.state_hash(), v2_snapshot_hash);
        assert_eq!(snapshot.recompute_state_hash()?, v2_snapshot_hash);
        assert_eq!(
            encode_company_lifecycle_snapshot(&snapshot)?,
            expected_v2_json
        );
        let (decoded, hash_candidates, requires_canonical_rewrite) =
            decode_company_lifecycle_snapshot_with_state_hash_candidates(COMPANY_JSON)?;
        assert_eq!(decoded.state_hash(), v2_snapshot_hash);
        assert_eq!(decoded, snapshot);
        assert_eq!(
            hash_candidates,
            vec![
                v2_snapshot_hash.to_owned(),
                value("SnapshotHash")?.to_owned()
            ]
        );
        assert!(requires_canonical_rewrite);
        assert_eq!(
            encode_company_lifecycle_snapshot(&decoded)?,
            expected_v2_json
        );
        Ok(())
    }

    #[test]
    fn catalog_identity_lifecycle_snapshot_round_trips_exactly(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let identity = CompanyIdentityV1::from_catalog(
            CompanyCatalogOriginV1::new(
                "vanilla".to_owned(),
                "hegemony".to_owned(),
                "industry".to_owned(),
                "company.hegemony.aurelian_industrial_group".to_owned(),
            )?,
            "heavy_industry".to_owned(),
            5,
            "company.hegemony.industry".to_owned(),
        )?;
        let observation = observation("market-a", "sxb-market-a")?;
        let state = CompanyLifecycleStateV1::new(
            identity.clone(),
            MarketExistence::Present,
            ObservationQuality::Valid,
            HistoryMaturity::PartialHistory,
            OwnershipReview::None,
            InstrumentLifecycle::Active,
            false,
            1,
            1,
            1,
            0,
            0,
            0,
            0,
            7,
            Some("a".repeat(64)),
            "b".repeat(64),
            "c".repeat(64),
            RatePpm::from_unit_interval(750_000)?,
            1_000,
            2_000,
            vec!["market-a".to_owned()],
            vec![observation.clone()],
            Vec::new(),
            Vec::new(),
            "d".repeat(64),
        )?;
        let event = CompanyLifecycleEventV1::new(
            "company-event-catalog".to_owned(),
            "company-event-key-catalog".to_owned(),
            identity.company_id().to_owned(),
            None,
            state.clone(),
            7,
            "e".repeat(64),
            CompanyLifecycleReasonCodeV1::CompanyRegistered,
            "d".repeat(64),
        )?;
        let batch = CompanyObservationBatchV1::new(
            "scan-catalog".to_owned(),
            "company-batch-catalog".to_owned(),
            1,
            7,
            CompanyScanStatus::Complete,
            true,
            false,
            1,
            "e".repeat(64),
            vec![observation],
            Vec::new(),
        )?;
        let record =
            CompanyLifecycleBatchRecordV1::new(batch, "d".repeat(64), vec![event.clone()])?;
        let snapshot = CompanyLifecycleSnapshotV1::new(vec![state], vec![event], vec![record], 1)?;
        let encoded = encode_company_lifecycle_snapshot(&snapshot)?;
        assert!(encoded.contains("\"catalog_origin\":{"));
        let decoded = decode_company_lifecycle_snapshot(&encoded)?;
        assert_eq!(decoded, snapshot);
        assert_eq!(
            decoded.states()[0].identity().company_id(),
            identity.company_id()
        );
        assert!(decoded.states()[0].identity().catalog_origin().is_some());
        assert_eq!(encode_company_lifecycle_snapshot(&decoded)?, encoded);
        Ok(())
    }

    #[test]
    fn empty_snapshot_round_trips_exactly() -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = CompanyLifecycleSnapshotV1::empty()?;
        let encoded = encode_company_lifecycle_snapshot(&snapshot)?;
        let decoded = decode_company_lifecycle_snapshot(&encoded)?;
        assert_eq!(decoded, snapshot);
        assert_eq!(encode_company_lifecycle_snapshot(&decoded)?, encoded);
        Ok(())
    }

    #[test]
    fn compact_binary_snapshot_deduplicates_history_and_rejects_pool_tamper(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let identity = CompanyIdentityV1::new(
            CompanyAggregationKindV1::FactionSectorConsortium,
            "hegemony".to_owned(),
            "core".to_owned(),
            None,
            0,
            "company.hegemony.core".to_owned(),
        )?;
        let observation = observation("market-a", "sxb-market-a")?;
        let policy_hash = "d".repeat(64);
        let mut previous: Option<CompanyLifecycleStateV1> = None;
        let mut events = Vec::new();
        for index in 0..64_u64 {
            let state = CompanyLifecycleStateV1::new(
                identity.clone(),
                MarketExistence::Present,
                ObservationQuality::Valid,
                HistoryMaturity::PartialHistory,
                OwnershipReview::None,
                InstrumentLifecycle::Active,
                false,
                index + 1,
                index as u32 + 1,
                1,
                0,
                0,
                0,
                0,
                7 + i64::try_from(index)?,
                Some(format!("{:064x}", index + 1)),
                format!("{:064x}", 100 + index),
                format!("{:064x}", 200 + index),
                RatePpm::from_unit_interval(750_000)?,
                1_000 + index,
                2_000 + index,
                vec!["market-a".to_owned()],
                vec![observation.clone()],
                Vec::new(),
                Vec::new(),
                policy_hash.clone(),
            )?;
            events.push(CompanyLifecycleEventV1::new(
                format!("company-event-{index:03}"),
                format!("company-event-key-{index:03}"),
                identity.company_id().to_owned(),
                previous.clone(),
                state.clone(),
                7,
                format!("{:064x}", 1_000 + index),
                CompanyLifecycleReasonCodeV1::ObservationUpdated,
                policy_hash.clone(),
            )?);
            previous = Some(state);
        }
        let latest = previous.ok_or("history is empty")?;
        let batch = CompanyObservationBatchV1::new(
            "scan-compact".to_owned(),
            "company-batch-compact".to_owned(),
            1,
            7,
            CompanyScanStatus::Complete,
            true,
            false,
            1,
            "e".repeat(64),
            vec![observation],
            Vec::new(),
        )?;
        let record = CompanyLifecycleBatchRecordV1::new(batch, policy_hash, events.clone())?;
        let snapshot = CompanyLifecycleSnapshotV1::new(vec![latest], events, vec![record], 1)?;
        let compact = encode_company_lifecycle_snapshot_binary(&snapshot)?;
        let legacy_document = SnapshotBinaryJson::from(company_lifecycle_snapshot_document(
            &snapshot,
            false,
            snapshot.state_hash(),
            COMPANY_LIFECYCLE_CANONICAL_ENCODING_VERSION,
        ));
        let legacy = encode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &legacy_document,
            MAX_CANONICAL_BYTES,
        )?;
        assert!(
            compact.len() * 10 < legacy.len() * 6,
            "compact={} legacy={}",
            compact.len(),
            legacy.len()
        );
        let (decoded, candidates, rewrite) =
            decode_company_lifecycle_snapshot_binary_with_state_hash_candidates(&compact)?;
        assert_eq!(decoded, snapshot);
        assert_eq!(candidates, vec![snapshot.state_hash().to_owned()]);
        assert!(!rewrite);
        let (legacy_decoded, _, rewrite) =
            decode_company_lifecycle_snapshot_binary_with_state_hash_candidates(&legacy)?;
        assert_eq!(legacy_decoded, snapshot);
        assert!(rewrite);
        let cloned_event = snapshot.events()[0].clone();
        assert!(Arc::ptr_eq(
            &snapshot.events()[0].after_state,
            &cloned_event.after_state
        ));

        let mut bad_index: CompactSnapshotBinaryJson = decode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &compact,
            MAX_CANONICAL_BYTES,
        )?;
        bad_index.events[16].after_state_index = u32::MAX;
        let corrupted = encode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &bad_index,
            MAX_CANONICAL_BYTES,
        )?;
        assert!(decode_company_lifecycle_snapshot_binary(&corrupted).is_err());

        let mut duplicate_pool: CompactSnapshotBinaryJson = decode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &compact,
            MAX_CANONICAL_BYTES,
        )?;
        duplicate_pool
            .observation_pool
            .push(duplicate_pool.observation_pool[0].clone());
        let corrupted = encode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &duplicate_pool,
            MAX_CANONICAL_BYTES,
        )?;
        assert!(decode_company_lifecycle_snapshot_binary(&corrupted).is_err());
        Ok(())
    }

    #[test]
    fn canonical_multi_observation_batch_round_trips_equal(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let base = decode_company_lifecycle_snapshot(COMPANY_JSON)?;
        let state = base.states()[0].clone();
        let event = base.events()[0].clone();
        let batch = CompanyObservationBatchV1::new(
            "scan-two".to_owned(),
            "company-batch-two".to_owned(),
            1,
            7,
            CompanyScanStatus::Complete,
            true,
            false,
            1,
            "e".repeat(64),
            vec![
                observation("market-a", "sxb-market-a")?,
                observation("market-b", "sxb-market-b")?,
            ],
            Vec::new(),
        )?;
        let record = CompanyLifecycleBatchRecordV1::new(
            batch,
            state.policy_hash.clone(),
            vec![event.clone()],
        )?;
        let snapshot = CompanyLifecycleSnapshotV1::new(vec![state], vec![event], vec![record], 1)?;
        let encoded = encode_company_lifecycle_snapshot(&snapshot)?;
        let decoded = decode_company_lifecycle_snapshot(&encoded)?;
        assert_eq!(decoded, snapshot);
        assert_eq!(encode_company_lifecycle_snapshot(&decoded)?, encoded);
        Ok(())
    }

    #[test]
    fn preserved_canonical_observation_order_remains_logically_equal(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let base = decode_company_lifecycle_snapshot(COMPANY_JSON)?;
        let state = base.states()[0].clone();
        let event = base.events()[0].clone();
        let batch = CompanyObservationBatchV1::new_with_preserved_order(
            "scan-preserved-canonical".to_owned(),
            "company-batch-preserved-canonical".to_owned(),
            1,
            7,
            CompanyScanStatus::Complete,
            true,
            false,
            1,
            "e".repeat(64),
            vec![
                observation("market-a", "sxb-market-a")?,
                observation("market-b", "sxb-market-b")?,
            ],
            Vec::new(),
            true,
        )?;
        let record = CompanyLifecycleBatchRecordV1::new(
            batch,
            state.policy_hash.clone(),
            vec![event.clone()],
        )?;
        let snapshot = CompanyLifecycleSnapshotV1::new(vec![state], vec![event], vec![record], 1)?;
        let decoded =
            decode_company_lifecycle_snapshot(&encode_company_lifecycle_snapshot(&snapshot)?)?;
        assert_eq!(decoded, snapshot);
        Ok(())
    }

    #[test]
    fn legacy_observation_order_round_trips_exactly() -> Result<(), Box<dyn std::error::Error>> {
        let base = decode_company_lifecycle_snapshot(COMPANY_JSON)?;
        let state = base.states()[0].clone();
        let event = base.events()[0].clone();
        let batch = CompanyObservationBatchV1::new_with_preserved_order(
            "scan-legacy-order".to_owned(),
            "company-batch-legacy-order".to_owned(),
            1,
            7,
            CompanyScanStatus::Complete,
            true,
            false,
            1,
            "e".repeat(64),
            vec![
                observation("market-b", "sxb-market-b")?,
                observation("market-a", "sxb-market-a")?,
            ],
            Vec::new(),
            true,
        )?;
        let record = CompanyLifecycleBatchRecordV1::new(
            batch,
            state.policy_hash.clone(),
            vec![event.clone()],
        )?;
        let snapshot = CompanyLifecycleSnapshotV1::new(vec![state], vec![event], vec![record], 1)?;
        let encoded = encode_company_lifecycle_snapshot(&snapshot)?;
        assert_eq!(
            snapshot.batches()[0]
                .batch()
                .hash_observations
                .as_ref()
                .map(|values| {
                    values
                        .iter()
                        .map(CompanyMarketObservationV1::market_id)
                        .collect::<Vec<_>>()
                }),
            Some(vec!["market-b", "market-a"])
        );
        let decoded = decode_company_lifecycle_snapshot(&encoded)?;
        assert_eq!(decoded, snapshot);
        assert_eq!(encode_company_lifecycle_snapshot(&decoded)?, encoded);
        Ok(())
    }

    #[test]
    fn decoder_rejects_noncanonical_and_tampered_documents(
    ) -> Result<(), Box<dyn std::error::Error>> {
        assert!(decode_company_lifecycle_snapshot(COMPANY_JSON).is_ok());

        let trailing_newline = format!("{COMPANY_JSON}\n");
        assert!(decode_company_lifecycle_snapshot(&trailing_newline).is_err());

        let unknown = COMPANY_JSON.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"unexpected\":0",
            1,
        );
        assert!(decode_company_lifecycle_snapshot(&unknown).is_err());

        let duplicate = COMPANY_JSON.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"schema_version\":1",
            1,
        );
        assert!(decode_company_lifecycle_snapshot(&duplicate).is_err());

        let zero_hash = "0".repeat(64);
        for expected in [
            value("StateHash")?,
            value("EventHash")?,
            value("BatchHash")?,
            value("BatchRecordHash")?,
            value("SnapshotHash")?,
        ] {
            let tampered = COMPANY_JSON.replacen(expected, &zero_hash, 1);
            assert_ne!(tampered, COMPANY_JSON);
            assert!(decode_company_lifecycle_snapshot(&tampered).is_err());
        }
        Ok(())
    }

    #[test]
    fn decoder_accepts_legacy_sorted_batch_event_ids() -> Result<(), Box<dyn std::error::Error>> {
        let base = decode_company_lifecycle_snapshot(COMPANY_JSON)?;
        let state = base.states()[0].clone();
        let observation = state.market_observations()[0].clone();
        let first = CompanyLifecycleEventV1::new(
            "event-z".to_owned(),
            "event-key-z".to_owned(),
            state.identity().company_id().to_owned(),
            None,
            state.clone(),
            7,
            "e".repeat(64),
            CompanyLifecycleReasonCodeV1::CompanyRegistered,
            state.policy_hash.clone(),
        )?;
        let second = CompanyLifecycleEventV1::new(
            "event-a".to_owned(),
            "event-key-a".to_owned(),
            state.identity().company_id().to_owned(),
            None,
            state.clone(),
            7,
            "e".repeat(64),
            CompanyLifecycleReasonCodeV1::CompanyRegistered,
            state.policy_hash.clone(),
        )?;
        let batch = CompanyObservationBatchV1::new(
            "scan-order".to_owned(),
            "company-batch-order".to_owned(),
            1,
            7,
            CompanyScanStatus::Complete,
            true,
            false,
            1,
            "e".repeat(64),
            vec![observation],
            Vec::new(),
        )?;
        let record = CompanyLifecycleBatchRecordV1::new(
            batch,
            state.policy_hash.clone(),
            vec![first.clone(), second.clone()],
        )?;
        let snapshot =
            CompanyLifecycleSnapshotV1::new(vec![state], vec![first, second], vec![record], 1)?;
        let canonical = encode_company_lifecycle_snapshot(&snapshot)?;
        let legacy = encode_company_lifecycle_snapshot_with_event_order(&snapshot, true)?;
        assert_ne!(canonical, legacy);

        let decoded = decode_company_lifecycle_snapshot(&legacy)?;
        assert_eq!(
            decoded.batches()[0]
                .events()
                .iter()
                .map(CompanyLifecycleEventV1::event_id)
                .collect::<Vec<_>>(),
            vec!["event-z", "event-a"]
        );
        assert_eq!(encode_company_lifecycle_snapshot(&decoded)?, canonical);
        Ok(())
    }

    #[test]
    fn constructors_reject_values_outside_java_ranges() -> Result<(), Box<dyn std::error::Error>> {
        assert!(CompanyIdentityV1::new(
            CompanyAggregationKindV1::FactionSectorConsortium,
            "hegemony".to_owned(),
            "core".to_owned(),
            None,
            i64::MAX as u64 + 1,
            "company.hegemony.core".to_owned(),
        )
        .is_err());

        let base = decode_company_lifecycle_snapshot(COMPANY_JSON)?;
        let state = base.states()[0].clone();
        assert!(CompanyLifecycleStateV1::new(
            state.identity().clone(),
            state.market_existence(),
            state.observation_quality(),
            state.history_maturity(),
            state.ownership_review(),
            state.instrument_lifecycle(),
            false,
            state.lifecycle_version,
            0,
            i32::MAX as u32 + 1,
            0,
            0,
            0,
            0,
            state.last_valid_observation_game_day,
            state.last_source_observation_hash.clone(),
            state.market_fingerprint_set_hash.clone(),
            state.ownership_evidence_hash.clone(),
            state.coverage,
            state.economic_flow_proxy,
            state.asset_proxy,
            state.covered_market_ids.clone(),
            state.market_observations.clone(),
            state.missing_market_ids.clone(),
            state.blockers.clone(),
            state.policy_hash.clone(),
        )
        .is_err());
        Ok(())
    }

    #[test]
    fn lifecycle_blockers_sort_by_persisted_name() -> Result<(), Box<dyn std::error::Error>> {
        let base = decode_company_lifecycle_snapshot(COMPANY_JSON)?;
        let state = base.states()[0].clone();
        let blocked = CompanyLifecycleStateV1::new(
            state.identity().clone(),
            state.market_existence(),
            state.observation_quality(),
            state.history_maturity(),
            state.ownership_review(),
            state.instrument_lifecycle(),
            false,
            state.lifecycle_version,
            state.valid_observation_windows,
            state.consecutive_complete_present_scans,
            state.consecutive_complete_missing_scans,
            state.consecutive_rebirth_scans,
            state.consecutive_ownership_stable_scans,
            state.consecutive_below_delist_scans,
            state.last_valid_observation_game_day,
            state.last_source_observation_hash.clone(),
            state.market_fingerprint_set_hash.clone(),
            state.ownership_evidence_hash.clone(),
            state.coverage,
            state.economic_flow_proxy,
            state.asset_proxy,
            state.covered_market_ids.clone(),
            state.market_observations.clone(),
            state.missing_market_ids.clone(),
            vec![
                CompanyLifecycleBlockerV1::PlayerOwnedMarket,
                CompanyLifecycleBlockerV1::DelistPending,
            ],
            state.policy_hash.clone(),
        )?;
        assert_eq!(
            blocked.blockers(),
            &[
                CompanyLifecycleBlockerV1::DelistPending,
                CompanyLifecycleBlockerV1::PlayerOwnedMarket,
            ]
        );
        Ok(())
    }
}
