//! 经济公司投影到确定性生命周期观察批次的构建规则。
//!
//! 职责：按市场聚合来源、计算经济流与所有权、生成市场证据指纹、推导删除证据并构建 fallback 批次。
//! 边界：只消费显式事实，不访问游戏 API、UI、JNI、配置或持久化状态。

use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    CompanyAggregationKindV1, CompanyMarketObservationV1, CompanyMarketOwnership,
    CompanyMarketVisibility, CompanyObservationBatchV1, CompanyScanStatus,
};
use sxb_types::RatePpm;

const ENVIRONMENT_GENERATION: u64 = 1;
const DISPLAY_HASH_LENGTH: usize = 24;
const FULL_COVERAGE_PPM: i64 = 1_000_000;
const MARKET_GENERATION: u64 = 1;

/// 观察工厂输入或输出不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyCompanyObservationErrorV1 {
    /// 标识、日期、哈希、身份或聚合结果不满足契约。
    InvalidInput,
}

impl EconomyCompanyObservationErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        "SXB-COMPANY-OBSERVATION-INPUT"
    }
}

/// 经济公司的来源种类。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyCompanyObservationSourceKindV1 {
    /// 生产性或商业行业实例。
    Industry,
    /// 市场附加结构。
    Structure,
    /// 需要保守处理的公共行业类型。
    Other,
    /// 无法安全确定来源类型。
    Unknown,
}

impl EconomyCompanyObservationSourceKindV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Industry => "INDUSTRY",
            Self::Structure => "STRUCTURE",
            Self::Other => "OTHER",
            Self::Unknown => "UNKNOWN",
        }
    }
}

/// 单条公司投影来源的原始市场、分类与运营事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyObservationSourceFactV1 {
    /// 稳定外部市场标识。
    pub market_id: String,
    /// 来源分类批次中的规范哈希。
    pub classification_hash: String,
    /// 来源行业种类。
    pub kind: EconomyCompanyObservationSourceKindV1,
    /// 所属市场是否由玩家拥有。
    pub player_owned: bool,
    /// 来源是否正常运作。
    pub functional: bool,
    /// 来源是否存在活跃破坏。
    pub disrupted: bool,
}

/// 一家经济公司形成生命周期观察所需的原始投影事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyObservationProjectionFactV1 {
    /// 公司规范身份标识；与外部市场标识共同派生跨日稳定的市场实例。
    pub company_id: String,
    /// 公司所属势力标识。
    pub faction_id: String,
    /// 公司规范化行业标识。
    pub normalized_sector: String,
    /// 已知收入聚合总和，单位 minor units。
    pub income_known_sum_minor_units: i64,
    /// 保留的投影来源事实。
    pub sources: Vec<EconomyCompanyObservationSourceFactV1>,
}

/// 非基本面 fallback 公司的身份事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FallbackCompanyObservationIdentityFactV1 {
    /// 公司聚合形式。
    pub aggregation_kind: CompanyAggregationKindV1,
    /// 公司所属势力标识。
    pub faction_id: String,
    /// 公司规范化行业标识。
    pub normalized_sector: String,
    /// 可选独立市场身份。
    pub independent_market_id: Option<String>,
}

/// 将一家公司投影按市场聚合为确定性生命周期观察。
pub fn project_economy_company_observations(
    projection: &EconomyCompanyObservationProjectionFactV1,
) -> Result<Vec<CompanyMarketObservationV1>, EconomyCompanyObservationErrorV1> {
    let mut sources: Vec<&EconomyCompanyObservationSourceFactV1> =
        projection.sources.iter().collect();
    sources.sort_by(|left, right| {
        left.market_id
            .cmp(&right.market_id)
            .then_with(|| left.classification_hash.cmp(&right.classification_hash))
    });
    for source in &sources {
        require_sha256(&source.classification_hash)?;
    }
    let source_count = i64::try_from(sources.len().max(1))
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    let per_source_flow = projection
        .income_known_sum_minor_units
        .max(0)
        .checked_div(source_count)
        .ok_or(EconomyCompanyObservationErrorV1::InvalidInput)?;
    let mut sources_by_market: BTreeMap<&str, Vec<&EconomyCompanyObservationSourceFactV1>> =
        BTreeMap::new();
    for source in sources {
        sources_by_market
            .entry(source.market_id.as_str())
            .or_default()
            .push(source);
    }

    let mut observations = Vec::with_capacity(sources_by_market.len());
    for (market_id, market_sources) in sources_by_market {
        let player_owned = market_sources.iter().any(|source| source.player_owned);
        let active_economy = market_sources
            .iter()
            .any(|source| source.functional && !source.disrupted);
        let market_source_count = i64::try_from(market_sources.len())
            .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
        let economic_flow = per_source_flow
            .checked_mul(market_source_count)
            .ok_or(EconomyCompanyObservationErrorV1::InvalidInput)?;
        let economic_flow = u64::try_from(economic_flow)
            .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
        let market_fingerprint = market_fingerprint(market_id, &market_sources)?;
        let market_instance_id = market_instance_id(&projection.company_id, market_id)?;
        let ownership = if player_owned {
            CompanyMarketOwnership::Player
        } else {
            CompanyMarketOwnership::Npc
        };
        let owner_faction_id = Some(projection.faction_id.clone());
        observations.push(
            CompanyMarketObservationV1::new(
                market_id.to_owned(),
                market_instance_id,
                market_fingerprint,
                owner_faction_id,
                ownership,
                CompanyMarketVisibility::Visible,
                projection.normalized_sector.clone(),
                true,
                full_coverage()?,
                economic_flow,
                economic_flow,
                true,
                active_economy,
                MARKET_GENERATION,
                false,
            )
            .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?,
        );
    }
    Ok(observations)
}

/// 从完整公司投影集合创建生命周期观察批次，并显式计算缺失市场删除证据。
#[allow(clippy::too_many_arguments)]
pub fn create_economy_company_observation_batch(
    projections: &[EconomyCompanyObservationProjectionFactV1],
    projection_batch_hash: &str,
    game_day: i64,
    capture_sequence: i64,
    baseline_ready: bool,
    expected_market_ids: &[String],
) -> Result<CompanyObservationBatchV1, EconomyCompanyObservationErrorV1> {
    require_sha256(projection_batch_hash)?;
    if game_day < 0 || capture_sequence < 0 {
        return Err(EconomyCompanyObservationErrorV1::InvalidInput);
    }
    let observations = project_company_observations(projections)?;
    let current_market_ids: BTreeSet<&str> = observations
        .iter()
        .map(CompanyMarketObservationV1::market_id)
        .collect();
    let deletion_evidence_market_ids: Vec<String> = expected_market_ids
        .iter()
        .filter(|market_id| !current_market_ids.contains(market_id.as_str()))
        .cloned()
        .collect();
    build_company_observation_batch(
        observations,
        projection_batch_hash,
        game_day,
        capture_sequence,
        baseline_ready,
        CompanyScanStatus::Complete,
        deletion_evidence_market_ids,
    )
}

/// 使用调用方给出的全局市场消失证据构建批次，并保留扫描完整度。
///
/// 投影观察只包含目录内合格公司的来源，不能用来判断某个市场是否已经从星区消失；
/// 调用方必须根据完整原始市场集合计算删除证据。非完整扫描必须以 `Partial` 写入批次，
/// 由生命周期引擎记录但不应用任何状态变化。
#[allow(clippy::too_many_arguments)]
pub(crate) fn create_economy_company_observation_batch_with_evidence(
    projections: &[EconomyCompanyObservationProjectionFactV1],
    projection_batch_hash: &str,
    game_day: i64,
    capture_sequence: i64,
    baseline_ready: bool,
    scan_status: CompanyScanStatus,
    deletion_evidence_market_ids: Vec<String>,
) -> Result<CompanyObservationBatchV1, EconomyCompanyObservationErrorV1> {
    require_sha256(projection_batch_hash)?;
    if game_day < 0 || capture_sequence < 0 {
        return Err(EconomyCompanyObservationErrorV1::InvalidInput);
    }
    let observations = project_company_observations(projections)?;
    build_company_observation_batch(
        observations,
        projection_batch_hash,
        game_day,
        capture_sequence,
        baseline_ready,
        scan_status,
        deletion_evidence_market_ids,
    )
}

fn project_company_observations(
    projections: &[EconomyCompanyObservationProjectionFactV1],
) -> Result<Vec<CompanyMarketObservationV1>, EconomyCompanyObservationErrorV1> {
    let mut observations = Vec::new();
    for projection in projections {
        observations.extend(project_economy_company_observations(projection)?);
    }
    Ok(observations)
}

#[allow(clippy::too_many_arguments)]
fn build_company_observation_batch(
    observations: Vec<CompanyMarketObservationV1>,
    projection_batch_hash: &str,
    game_day: i64,
    capture_sequence: i64,
    baseline_ready: bool,
    scan_status: CompanyScanStatus,
    deletion_evidence_market_ids: Vec<String>,
) -> Result<CompanyObservationBatchV1, EconomyCompanyObservationErrorV1> {
    let short_hash = &projection_batch_hash[..DISPLAY_HASH_LENGTH];
    CompanyObservationBatchV1::new(
        format!("company-scan-{game_day}-{short_hash}"),
        format!("company-scan-{game_day}-{capture_sequence}-{baseline_ready}-{short_hash}"),
        u64::try_from(capture_sequence)
            .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?,
        u64::try_from(game_day).map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?,
        scan_status,
        true,
        baseline_ready,
        ENVIRONMENT_GENERATION,
        projection_batch_hash.to_owned(),
        observations,
        deletion_evidence_market_ids,
    )
    .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)
}

/// 为无法形成基本面公司的公共市场创建明确的非基本面 fallback 观察批次。
#[allow(clippy::too_many_arguments)]
pub fn create_fallback_company_observation_batch(
    company: &FallbackCompanyObservationIdentityFactV1,
    market_id: &str,
    source_evidence_hash: &str,
    player_owned: bool,
    game_day: i64,
    baseline_ready: bool,
) -> Result<CompanyObservationBatchV1, EconomyCompanyObservationErrorV1> {
    require_sha256(source_evidence_hash)?;
    if game_day < 0 {
        return Err(EconomyCompanyObservationErrorV1::InvalidInput);
    }
    let consortium = matches!(
        company.aggregation_kind,
        CompanyAggregationKindV1::FactionSectorConsortium
            | CompanyAggregationKindV1::CatalogPortableCompany
    ) && company.independent_market_id.is_none();
    let independent = company.aggregation_kind
        == CompanyAggregationKindV1::IndependentMarketCompany
        && company.independent_market_id.as_deref() == Some(market_id);
    if !consortium && !independent {
        return Err(EconomyCompanyObservationErrorV1::InvalidInput);
    }

    let observation = CompanyMarketObservationV1::new(
        market_id.to_owned(),
        format!("eqm-{}", &source_evidence_hash[..DISPLAY_HASH_LENGTH]),
        source_evidence_hash.to_owned(),
        Some(company.faction_id.clone()),
        if player_owned {
            CompanyMarketOwnership::Player
        } else {
            CompanyMarketOwnership::Npc
        },
        CompanyMarketVisibility::Visible,
        company.normalized_sector.clone(),
        true,
        full_coverage()?,
        0,
        0,
        true,
        true,
        MARKET_GENERATION,
        false,
    )
    .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    let fallback_hash = fingerprint_set_hash(std::slice::from_ref(&observation))?;
    let game_day_u64 =
        u64::try_from(game_day).map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    CompanyObservationBatchV1::new(
        format!(
            "fallback-scan-{game_day}-{}",
            &fallback_hash[..DISPLAY_HASH_LENGTH]
        ),
        format!("fallback-scan-{game_day}-{baseline_ready}"),
        0,
        game_day_u64,
        CompanyScanStatus::Complete,
        true,
        baseline_ready,
        ENVIRONMENT_GENERATION,
        fallback_hash,
        vec![observation],
        Vec::new(),
    )
    .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)
}

fn market_fingerprint(
    market_id: &str,
    sources: &[&EconomyCompanyObservationSourceFactV1],
) -> Result<String, EconomyCompanyObservationErrorV1> {
    let mut writer = CanonicalWriter::new("SXB_COMPANY_MARKET_EVIDENCE_V1")
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    writer
        .text(market_id)
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    writer
        .text(&sources.len().to_string())
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    for source in sources {
        writer
            .text(&source.classification_hash)
            .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
        writer
            .text(source.kind.persisted_name())
            .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    }
    Ok(writer.finish_hex())
}

fn market_instance_id(
    company_id: &str,
    market_id: &str,
) -> Result<String, EconomyCompanyObservationErrorV1> {
    // 实例身份只绑定公司和外部市场，不能包含每日会变化的经营证据。
    let mut writer = CanonicalWriter::new("SXB_COMPANY_MARKET_INSTANCE_V1")
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    writer
        .text(company_id)
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    writer
        .text(market_id)
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    let instance_hash = writer.finish_hex();
    Ok(format!("eqm-{}", &instance_hash[..DISPLAY_HASH_LENGTH]))
}

fn fingerprint_set_hash(
    observations: &[CompanyMarketObservationV1],
) -> Result<String, EconomyCompanyObservationErrorV1> {
    let mut values: Vec<String> = observations
        .iter()
        .map(|observation| {
            format!(
                "{}:{}:{}:{}",
                observation.market_id(),
                observation.market_instance_id(),
                observation.market_fingerprint_hash(),
                observation.market_generation()
            )
        })
        .collect();
    values.sort();
    let mut payload = String::new();
    for value in values {
        payload.push_str(&value);
        payload.push('|');
    }
    let mut writer = CanonicalWriter::new("COMPANY_MARKET_FINGERPRINT_SET_V1")
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    writer
        .text("")
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    writer
        .text(&payload)
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)?;
    Ok(writer.finish_hex())
}

fn full_coverage() -> Result<RatePpm, EconomyCompanyObservationErrorV1> {
    RatePpm::from_unit_interval(FULL_COVERAGE_PPM)
        .map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)
}

fn require_sha256(value: &str) -> Result<(), EconomyCompanyObservationErrorV1> {
    if value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        Ok(())
    } else {
        Err(EconomyCompanyObservationErrorV1::InvalidInput)
    }
}

#[cfg(test)]
mod tests {
    use super::{
        create_economy_company_observation_batch, create_fallback_company_observation_batch,
        project_economy_company_observations, EconomyCompanyObservationProjectionFactV1,
        EconomyCompanyObservationSourceFactV1, EconomyCompanyObservationSourceKindV1,
        FallbackCompanyObservationIdentityFactV1,
    };
    use sxb_corporate::{CompanyAggregationKindV1, CompanyMarketOwnership};

    #[test]
    fn combines_sources_in_one_market_and_preserves_exact_economic_flow() {
        let projection = projection(
            "company-hegemony-heavy",
            "hegemony",
            "heavy_industry",
            200,
            vec![
                source("market-a", 'a', true, false),
                source("market-a", 'b', true, false),
            ],
        );

        let observations = project_economy_company_observations(&projection).expect("observations");

        assert_eq!(1, observations.len());
        assert_eq!("market-a", observations[0].market_id());
        assert_eq!(200, observations[0].economic_flow_proxy());
        assert_eq!(200, observations[0].asset_proxy());
        assert_eq!(1_000_000, observations[0].coverage().ppm());
        assert!(observations[0].active_economy());
        assert_eq!(CompanyMarketOwnership::Npc, observations[0].ownership());
        assert_eq!(Some("hegemony"), observations[0].owner_faction_id());
    }

    #[test]
    fn different_companies_sharing_market_keep_distinct_market_instances() {
        let first = projection(
            "company-hegemony-heavy-a",
            "hegemony",
            "heavy_industry",
            100,
            vec![source("market-a", 'a', true, false)],
        );
        let second = projection(
            "company-hegemony-heavy-b",
            "hegemony",
            "heavy_industry",
            100,
            vec![source("market-a", 'b', true, false)],
        );
        let hash = "c".repeat(64);

        let batch =
            create_economy_company_observation_batch(&[first, second], &hash, 12, 0, false, &[])
                .expect("batch");

        assert_eq!(2, batch.observations().len());
        assert_ne!(
            batch.observations()[0].market_instance_id(),
            batch.observations()[1].market_instance_id()
        );
        assert_eq!("company-scan-12-cccccccccccccccccccccccc", batch.scan_id());
        assert_eq!(
            "company-scan-12-0-false-cccccccccccccccccccccccc",
            batch.idempotency_key()
        );
    }

    #[test]
    fn daily_operating_evidence_does_not_change_market_instance_identity(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let opening = projection(
            "company-hegemony-heavy",
            "hegemony",
            "heavy_industry",
            100,
            vec![source("market-a", 'a', true, false)],
        );
        let closing = projection(
            "company-hegemony-heavy",
            "hegemony",
            "heavy_industry",
            175,
            vec![source("market-a", 'b', true, false)],
        );

        let opening_observation =
            project_economy_company_observations(&opening).expect("opening observations");
        let closing_observation =
            project_economy_company_observations(&closing).expect("closing observations");

        assert_eq!(
            opening_observation[0].market_instance_id(),
            closing_observation[0].market_instance_id()
        );
        assert_ne!(
            opening_observation[0].market_fingerprint_hash(),
            closing_observation[0].market_fingerprint_hash()
        );
        Ok(())
    }

    #[test]
    fn missing_expected_market_becomes_explicit_deletion_evidence() {
        let hash = "d".repeat(64);
        let batch = create_economy_company_observation_batch(
            &[],
            &hash,
            21,
            3,
            true,
            &[
                "market-b".to_owned(),
                "market-a".to_owned(),
                "market-a".to_owned(),
            ],
        )
        .expect("batch");

        assert!(batch.observations().is_empty());
        assert_eq!(
            vec!["market-a".to_owned(), "market-b".to_owned()],
            batch.deletion_evidence_market_ids()
        );
        assert!(batch.baseline_ready());
        assert_eq!(3, batch.capture_sequence());
    }

    #[test]
    fn player_owned_and_disrupted_sources_update_market_state() {
        let projection = projection(
            "company-hegemony-heavy",
            "hegemony",
            "heavy_industry",
            50,
            vec![source("market-a", 'a', false, true)],
        );
        let observations = project_economy_company_observations(&projection).expect("observations");
        assert_eq!(CompanyMarketOwnership::Player, observations[0].ownership());
        assert_eq!(Some("hegemony"), observations[0].owner_faction_id());
        assert!(!observations[0].active_economy());
    }

    #[test]
    fn fallback_accepts_matching_independent_market_and_rejects_mismatch() {
        let company = FallbackCompanyObservationIdentityFactV1 {
            aggregation_kind: CompanyAggregationKindV1::IndependentMarketCompany,
            faction_id: "hegemony".to_owned(),
            normalized_sector: "heavy_industry".to_owned(),
            independent_market_id: Some("market-a".to_owned()),
        };
        let hash = "a".repeat(64);
        let batch = create_fallback_company_observation_batch(
            &company, "market-a", &hash, false, 12, false,
        )
        .expect("fallback");
        assert_eq!(1, batch.observations().len());
        assert_eq!(hash, batch.observations()[0].market_fingerprint_hash());
        assert_eq!(Some("hegemony"), batch.observations()[0].owner_faction_id());
        assert_eq!(64, batch.source_observation_hash().len());
        assert!(batch.scan_id().starts_with("fallback-scan-12-"));
        assert_eq!("fallback-scan-12-false", batch.idempotency_key());

        assert!(create_fallback_company_observation_batch(
            &company, "market-b", &hash, false, 12, false,
        )
        .is_err());
    }

    #[test]
    fn invalid_hash_and_negative_day_fail_closed() {
        let projection = projection(
            "company-hegemony-heavy",
            "hegemony",
            "heavy_industry",
            100,
            vec![source("market-a", 'a', true, false)],
        );
        assert!(project_economy_company_observations(&projection).is_ok());
        assert!(create_economy_company_observation_batch(
            &[projection],
            "not-a-hash",
            0,
            0,
            false,
            &[],
        )
        .is_err());
        assert!(
            create_economy_company_observation_batch(&[], &"a".repeat(64), -1, 0, false, &[],)
                .is_err()
        );
    }

    fn projection(
        company_id: &str,
        faction_id: &str,
        normalized_sector: &str,
        income_known_sum_minor_units: i64,
        sources: Vec<EconomyCompanyObservationSourceFactV1>,
    ) -> EconomyCompanyObservationProjectionFactV1 {
        EconomyCompanyObservationProjectionFactV1 {
            company_id: company_id.to_owned(),
            faction_id: faction_id.to_owned(),
            normalized_sector: normalized_sector.to_owned(),
            income_known_sum_minor_units,
            sources,
        }
    }

    fn source(
        market_id: &str,
        hash_character: char,
        functional: bool,
        player_owned: bool,
    ) -> EconomyCompanyObservationSourceFactV1 {
        EconomyCompanyObservationSourceFactV1 {
            market_id: market_id.to_owned(),
            classification_hash: hash_character.to_string().repeat(64),
            kind: EconomyCompanyObservationSourceKindV1::Industry,
            player_owned,
            functional,
            disrupted: !functional,
        }
    }
}
