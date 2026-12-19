//! 经济公司生命周期观察批次的无状态 ABI。
//!
//! 职责：严格解析投影、批次或 fallback 请求，调用 `sxb-application` 并返回闭合 DTO。
//! 边界：不读取运行时句柄、游戏 API、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    create_economy_company_observation_batch, create_fallback_company_observation_batch,
    project_economy_company_observations, EconomyCompanyObservationErrorV1,
    EconomyCompanyObservationProjectionFactV1, EconomyCompanyObservationSourceFactV1,
    EconomyCompanyObservationSourceKindV1, FallbackCompanyObservationIdentityFactV1,
};
use sxb_corporate::{
    CompanyAggregationKindV1, CompanyMarketObservationV1, CompanyMarketOwnership,
    CompanyMarketVisibility, CompanyObservationBatchV1, CompanyScanStatus,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum FactoryRequest {
    Project {
        projection: ProjectionRequest,
    },
    CreateBatch {
        projection_batch_hash: String,
        game_day: i64,
        capture_sequence: i64,
        baseline_ready: bool,
        expected_market_ids: Vec<String>,
        projections: Vec<ProjectionRequest>,
    },
    CreateFallback {
        company: CompanyIdentityRequest,
        market_id: String,
        source_evidence_hash: String,
        player_owned: bool,
        game_day: i64,
        baseline_ready: bool,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProjectionRequest {
    faction_id: String,
    normalized_sector: String,
    income_known_sum_minor_units: i64,
    sources: Vec<SourceRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SourceRequest {
    market_id: String,
    classification_hash: String,
    kind: String,
    player_owned: bool,
    functional: bool,
    disrupted: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyIdentityRequest {
    aggregation_kind: String,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FactoryResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    observations: Option<Vec<ObservationView>>,
    batch: Option<BatchView>,
}

impl FactoryResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            observations: None,
            batch: None,
        }
    }

    fn projected(observations: Vec<ObservationView>) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            observations: Some(observations),
            batch: None,
        }
    }

    fn created(batch: BatchView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "CREATED",
            diagnostic_code: None,
            observations: None,
            batch: Some(batch),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ObservationView {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Option<String>,
    ownership: &'static str,
    visibility: &'static str,
    normalized_sector: String,
    sector_classified: bool,
    coverage_ppm: i64,
    economic_flow_proxy: i64,
    asset_proxy: i64,
    readable: bool,
    active_economy: bool,
    market_generation: i64,
    replacement_evidence: bool,
}

impl ObservationView {
    fn try_from_value(
        observation: &CompanyMarketObservationV1,
    ) -> Result<Self, EconomyCompanyObservationErrorV1> {
        Ok(Self {
            market_id: observation.market_id().to_owned(),
            market_instance_id: observation.market_instance_id().to_owned(),
            market_fingerprint_hash: observation.market_fingerprint_hash().to_owned(),
            owner_faction_id: observation.owner_faction_id().map(str::to_owned),
            ownership: match observation.ownership() {
                CompanyMarketOwnership::Npc => "NPC",
                CompanyMarketOwnership::Player => "PLAYER",
                CompanyMarketOwnership::Unknown => "UNKNOWN",
            },
            visibility: match observation.visibility() {
                CompanyMarketVisibility::Visible => "VISIBLE",
                CompanyMarketVisibility::Hidden => "HIDDEN",
                CompanyMarketVisibility::Temporary => "TEMPORARY",
                CompanyMarketVisibility::Story => "STORY",
            },
            normalized_sector: observation.normalized_sector().to_owned(),
            sector_classified: observation.sector_classified(),
            coverage_ppm: observation.coverage().ppm(),
            economic_flow_proxy: checked_i64(observation.economic_flow_proxy())?,
            asset_proxy: checked_i64(observation.asset_proxy())?,
            readable: observation.readable(),
            active_economy: observation.active_economy(),
            market_generation: checked_i64(observation.market_generation())?,
            replacement_evidence: observation.replacement_evidence(),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct BatchView {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: i64,
    game_day: i64,
    scan_status: &'static str,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: i64,
    source_observation_hash: String,
    observations: Vec<ObservationView>,
    deletion_evidence_market_ids: Vec<String>,
}

impl BatchView {
    fn try_from_value(
        batch: &CompanyObservationBatchV1,
    ) -> Result<Self, EconomyCompanyObservationErrorV1> {
        let observations = batch
            .observations()
            .iter()
            .map(ObservationView::try_from_value)
            .collect::<Result<Vec<_>, _>>()?;
        Ok(Self {
            scan_id: batch.scan_id().to_owned(),
            idempotency_key: batch.idempotency_key().to_owned(),
            capture_sequence: checked_i64(batch.capture_sequence())?,
            game_day: checked_i64(batch.game_day())?,
            scan_status: match batch.scan_status() {
                CompanyScanStatus::Complete => "COMPLETE",
                CompanyScanStatus::Partial => "PARTIAL",
                CompanyScanStatus::Aborted => "ABORTED",
            },
            adapter_enabled: batch.adapter_enabled(),
            baseline_ready: batch.baseline_ready(),
            environment_generation: checked_i64(batch.environment_generation())?,
            source_observation_hash: batch.source_observation_hash().to_owned(),
            observations,
            deletion_evidence_market_ids: batch.deletion_evidence_market_ids().to_vec(),
        })
    }
}

pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(FactoryResponse::invalid("SXB-COMPANY-OBSERVATION-CAPACITY"));
    }
    let request: FactoryRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(FactoryResponse::invalid("SXB-COMPANY-OBSERVATION-REQUEST"));
        }
    };
    let response = match evaluate(request) {
        Ok(response) => response,
        Err(error) => FactoryResponse::invalid(error.diagnostic_code()),
    };
    serialize(response)
}

fn evaluate(request: FactoryRequest) -> Result<FactoryResponse, EconomyCompanyObservationErrorV1> {
    match request {
        FactoryRequest::Project { projection } => {
            let observations =
                project_economy_company_observations(&prepare_projection(projection)?)?
                    .iter()
                    .map(ObservationView::try_from_value)
                    .collect::<Result<Vec<_>, _>>()?;
            Ok(FactoryResponse::projected(observations))
        }
        FactoryRequest::CreateBatch {
            projection_batch_hash,
            game_day,
            capture_sequence,
            baseline_ready,
            expected_market_ids,
            projections,
        } => {
            let projections = projections
                .into_iter()
                .map(prepare_projection)
                .collect::<Result<Vec<_>, _>>()?;
            let batch = create_economy_company_observation_batch(
                &projections,
                &projection_batch_hash,
                game_day,
                capture_sequence,
                baseline_ready,
                &expected_market_ids,
            )?;
            Ok(FactoryResponse::created(BatchView::try_from_value(&batch)?))
        }
        FactoryRequest::CreateFallback {
            company,
            market_id,
            source_evidence_hash,
            player_owned,
            game_day,
            baseline_ready,
        } => {
            let company = FallbackCompanyObservationIdentityFactV1 {
                aggregation_kind: parse_aggregation_kind(&company.aggregation_kind)?,
                faction_id: company.faction_id,
                normalized_sector: company.normalized_sector,
                independent_market_id: company.independent_market_id,
            };
            let batch = create_fallback_company_observation_batch(
                &company,
                &market_id,
                &source_evidence_hash,
                player_owned,
                game_day,
                baseline_ready,
            )?;
            Ok(FactoryResponse::created(BatchView::try_from_value(&batch)?))
        }
    }
}

fn prepare_projection(
    projection: ProjectionRequest,
) -> Result<EconomyCompanyObservationProjectionFactV1, EconomyCompanyObservationErrorV1> {
    let sources = projection
        .sources
        .into_iter()
        .map(|source| {
            Ok(EconomyCompanyObservationSourceFactV1 {
                market_id: source.market_id,
                classification_hash: source.classification_hash,
                kind: parse_source_kind(&source.kind)?,
                player_owned: source.player_owned,
                functional: source.functional,
                disrupted: source.disrupted,
            })
        })
        .collect::<Result<Vec<_>, EconomyCompanyObservationErrorV1>>()?;
    Ok(EconomyCompanyObservationProjectionFactV1 {
        faction_id: projection.faction_id,
        normalized_sector: projection.normalized_sector,
        income_known_sum_minor_units: projection.income_known_sum_minor_units,
        sources,
    })
}

fn parse_source_kind(
    value: &str,
) -> Result<EconomyCompanyObservationSourceKindV1, EconomyCompanyObservationErrorV1> {
    match value {
        "INDUSTRY" => Ok(EconomyCompanyObservationSourceKindV1::Industry),
        "STRUCTURE" => Ok(EconomyCompanyObservationSourceKindV1::Structure),
        "OTHER" => Ok(EconomyCompanyObservationSourceKindV1::Other),
        "UNKNOWN" => Ok(EconomyCompanyObservationSourceKindV1::Unknown),
        _ => Err(EconomyCompanyObservationErrorV1::InvalidInput),
    }
}

fn parse_aggregation_kind(
    value: &str,
) -> Result<CompanyAggregationKindV1, EconomyCompanyObservationErrorV1> {
    match value {
        "FACTION_SECTOR_CONSORTIUM" => Ok(CompanyAggregationKindV1::FactionSectorConsortium),
        "INDEPENDENT_MARKET_COMPANY" => Ok(CompanyAggregationKindV1::IndependentMarketCompany),
        "CATALOG_PORTABLE_COMPANY" => Ok(CompanyAggregationKindV1::CatalogPortableCompany),
        _ => Err(EconomyCompanyObservationErrorV1::InvalidInput),
    }
}

fn checked_i64(value: u64) -> Result<i64, EconomyCompanyObservationErrorV1> {
    i64::try_from(value).map_err(|_| EconomyCompanyObservationErrorV1::InvalidInput)
}

fn serialize(response: FactoryResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-COMPANY-OBSERVATION-SERIALIZE\",\"observations\":null,\"batch\":null}".to_owned()
    })
}

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::Value;

    const CLASSIFICATION_HASH: &str =
        "411760dafdb19b75eb5fa330e43e774b3f5927ce48016a3369db968194fd7477";
    const PROJECTION_HASH: &str =
        "6baf60f2e17f351715d49dad678b2d8818b9b754ae4bbf02a08d95cfcfdf5535";

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn projection_json() -> String {
        format!(
            "{{\"factionId\":\"hegemony\",\"normalizedSector\":\"heavy_industry\",\
             \"incomeKnownSumMinorUnits\":100,\"sources\":[{{\"marketId\":\"market-a\",\
             \"classificationHash\":\"{CLASSIFICATION_HASH}\",\"kind\":\"INDUSTRY\",\
             \"playerOwned\":false,\"functional\":true,\"disrupted\":false}}]}}"
        )
    }

    #[test]
    fn projects_java_compatible_market_fingerprint_and_identity() {
        let response = parse(&evaluate_json(&format!(
            "{{\"operation\":\"PROJECT\",\"projection\":{}}}",
            projection_json()
        )));
        assert_eq!(response["status"], "PROJECTED");
        let observation = &response["observations"][0];
        assert_eq!(
            observation["marketFingerprintHash"],
            "a3e8bb6154e7db15c231e5ed723dc6eb86e389cda1bfb195f84a49197cb98315"
        );
        assert_eq!(
            observation["marketInstanceId"],
            "eqm-a3e8bb6154e7db15c231e5ed"
        );
        assert_eq!(observation["economicFlowProxy"], 100);
        assert_eq!(observation["assetProxy"], 100);
        assert_eq!(observation["ownerFactionId"], "hegemony");
        assert_eq!(observation["ownership"], "NPC");
    }

    #[test]
    fn creates_java_compatible_batch_identity_and_deletion_evidence() {
        let response = parse(&evaluate_json(&format!(
            "{{\"operation\":\"CREATE_BATCH\",\"projectionBatchHash\":\"{PROJECTION_HASH}\",\
             \"gameDay\":12,\"captureSequence\":0,\"baselineReady\":false,\
             \"expectedMarketIds\":[\"market-a\",\"market-b\"],\"projections\":[{}]}}",
            projection_json()
        )));
        assert_eq!(response["status"], "CREATED");
        let batch = &response["batch"];
        assert_eq!(batch["scanId"], "company-scan-12-6baf60f2e17f351715d49dad");
        assert_eq!(
            batch["idempotencyKey"],
            "company-scan-12-0-false-6baf60f2e17f351715d49dad"
        );
        assert_eq!(batch["deletionEvidenceMarketIds"][0], "market-b");
        assert_eq!(batch["observations"][0]["marketId"], "market-a");
    }

    #[test]
    fn creates_java_compatible_fallback_fingerprint_set() {
        let response = parse(&evaluate_json(
            "{\"operation\":\"CREATE_FALLBACK\",\"company\":{\
             \"aggregationKind\":\"INDEPENDENT_MARKET_COMPANY\",\"factionId\":\"hegemony\",\
             \"normalizedSector\":\"heavy_industry\",\"independentMarketId\":\"market-a\"},\
             \"marketId\":\"market-a\",\
             \"sourceEvidenceHash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\
             \"playerOwned\":false,\"gameDay\":12,\"baselineReady\":false}",
        ));
        assert_eq!(response["status"], "CREATED");
        let batch = &response["batch"];
        assert_eq!(
            batch["sourceObservationHash"],
            "663ba89bd91f15c53575314728b99acfea03f624dc3b43f1d6acebdf81c4e8a0"
        );
        assert_eq!(batch["scanId"], "fallback-scan-12-663ba89bd91f15c535753147");
        assert_eq!(batch["idempotencyKey"], "fallback-scan-12-false");
    }

    #[test]
    fn rejects_unknown_fields_and_domain_violations_closed() {
        let unknown = parse(&evaluate_json(&format!(
            "{{\"operation\":\"PROJECT\",\"projection\":{},\"extra\":true}}",
            projection_json()
        )));
        assert_eq!(unknown["diagnosticCode"], "SXB-COMPANY-OBSERVATION-REQUEST");
        assert!(unknown["observations"].is_null());
        assert!(unknown["batch"].is_null());

        let invalid = parse(&evaluate_json(&format!(
            "{{\"operation\":\"CREATE_BATCH\",\"projectionBatchHash\":\"{PROJECTION_HASH}\",\
             \"gameDay\":-1,\"captureSequence\":0,\"baselineReady\":false,\
             \"expectedMarketIds\":[],\"projections\":[]}}"
        )));
        assert_eq!(invalid["diagnosticCode"], "SXB-COMPANY-OBSERVATION-INPUT");
    }
}
