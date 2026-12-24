//! 产业停产现金流暴露与差分重估的无状态 ABI106。
//!
//! 职责：严格解析设施证据、行业观察、分类批次和公司投影来源，调用 `sxb-application`
//! 单源停产估值引擎并返回闭合投影或差分。
//! 边界：不读取 live handle、游戏 API、存档或其他可写业务状态；缺失金额保持不可用。
//! 失败语义：未知字段、缺失必填字段、非法枚举、未覆盖来源或定点溢出均返回稳定诊断。

use serde::{Deserialize, Serialize};
use sxb_application::{
    project_industry_disruption_for_companies_v1, project_industry_disruption_for_company_v1,
    project_industry_disruption_from_observations_v1, project_industry_disruption_v1,
    revalue_industry_disruption_v1, IndustryDisruptionClassificationV1,
    IndustryDisruptionCompanyProjectionV1, IndustryDisruptionFacilityDeltaV1,
    IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionFacilityValuationV1,
    IndustryDisruptionObservationV1, IndustryDisruptionProjectionV1, IndustryDisruptionReasonV1,
    IndustryDisruptionRevaluationV1, INDUSTRY_DISRUPTION_POLICY_VERSION_V1,
};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-DISRUPTION-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-DISRUPTION-CAPACITY";
const POLICY_DIAGNOSTIC: &str = "SXB-DISRUPTION-POLICY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-DISRUPTION-SERIALIZE";
const INPUT_DIAGNOSTIC: &str = "SXB-DISRUPTION-INPUT";

type Diagnostic = &'static str;
type ApiResult<T> = Result<T, Diagnostic>;

#[derive(Clone, Debug, Eq, PartialEq)]
struct Nullable<T>(Option<T>);

impl<'de, T> Deserialize<'de> for Nullable<T>
where
    T: Deserialize<'de>,
{
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        Option::<T>::deserialize(deserializer).map(Self)
    }
}

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum RequestJson {
    Project {
        evidence: Vec<FacilityEvidenceRequest>,
    },
    ProjectFromObservations {
        observations: Vec<ObservationRequest>,
    },
    ProjectForCompany {
        source_classification_hashes: Vec<String>,
        classifications: Vec<ClassificationRequest>,
    },
    ProjectForCompanies {
        projections: Vec<CompanyProjectionRequest>,
        classifications: Vec<ClassificationRequest>,
    },
    Revalue {
        previous: ProjectionInputRequest,
        current: ProjectionInputRequest,
        elapsed_days: i64,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FacilityEvidenceRequest {
    facility_id: String,
    monthly_income_minor_units: Nullable<i64>,
    remaining_disrupted_days_milli: Nullable<i64>,
    permanent_damage_minor_units: Nullable<i64>,
    restart_cost_minor_units: Nullable<i64>,
    functional: bool,
    disrupted: bool,
}

impl FacilityEvidenceRequest {
    fn into_domain(self) -> ApiResult<IndustryDisruptionFacilityEvidenceV1> {
        IndustryDisruptionFacilityEvidenceV1::new(
            self.facility_id,
            self.monthly_income_minor_units.0,
            self.remaining_disrupted_days_milli.0,
            self.permanent_damage_minor_units.0,
            self.restart_cost_minor_units.0,
            self.functional,
            self.disrupted,
        )
        .map_err(|error| error.diagnostic_code())
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationRequest {
    market_id: String,
    industry_id: String,
    monthly_income_minor_units: Nullable<i64>,
    remaining_disrupted_days_milli: Nullable<i64>,
    permanent_damage_minor_units: Nullable<i64>,
    restart_cost_minor_units: Nullable<i64>,
    functional: bool,
    disrupted: bool,
}

impl ObservationRequest {
    fn into_domain(self) -> IndustryDisruptionObservationV1 {
        IndustryDisruptionObservationV1 {
            market_id: self.market_id,
            industry_id: self.industry_id,
            monthly_income_minor_units: self.monthly_income_minor_units.0,
            remaining_disrupted_days_milli: self.remaining_disrupted_days_milli.0,
            permanent_damage_minor_units: self.permanent_damage_minor_units.0,
            restart_cost_minor_units: self.restart_cost_minor_units.0,
            functional: self.functional,
            disrupted: self.disrupted,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ClassificationRequest {
    classification_hash: String,
    observation: ObservationRequest,
}

impl ClassificationRequest {
    fn into_domain(self) -> IndustryDisruptionClassificationV1 {
        IndustryDisruptionClassificationV1 {
            classification_hash: self.classification_hash,
            observation: self.observation.into_domain(),
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyProjectionRequest {
    instrument_id: String,
    source_classification_hashes: Vec<String>,
}

impl CompanyProjectionRequest {
    fn into_domain(self) -> IndustryDisruptionCompanyProjectionV1 {
        IndustryDisruptionCompanyProjectionV1 {
            instrument_id: self.instrument_id,
            source_classification_hashes: self.source_classification_hashes,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProjectionInputRequest {
    policy_version: String,
    facilities: Vec<FacilityValuationRequest>,
}

impl ProjectionInputRequest {
    fn into_domain(self) -> ApiResult<IndustryDisruptionProjectionV1> {
        if self.policy_version != INDUSTRY_DISRUPTION_POLICY_VERSION_V1 {
            return Err(POLICY_DIAGNOSTIC);
        }
        let facilities = self
            .facilities
            .into_iter()
            .map(FacilityValuationRequest::into_domain)
            .collect::<ApiResult<Vec<_>>>()?;
        IndustryDisruptionProjectionV1::from_facilities(
            INDUSTRY_DISRUPTION_POLICY_VERSION_V1,
            facilities,
        )
        .map_err(|error| error.diagnostic_code())
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FacilityValuationRequest {
    facility_id: String,
    monthly_income_minor_units: Nullable<i64>,
    effective_remaining_disrupted_days_milli: Nullable<i64>,
    current_remaining_lost_income_minor_units: Nullable<i64>,
    one_day_income_loss_minor_units: Nullable<i64>,
    sixty_day_income_loss_minor_units: Nullable<i64>,
    one_hundred_twenty_day_income_loss_minor_units: Nullable<i64>,
    permanent_damage_minor_units: Nullable<i64>,
    restart_cost_minor_units: Nullable<i64>,
    reasons: Vec<String>,
}

impl FacilityValuationRequest {
    fn into_domain(self) -> ApiResult<IndustryDisruptionFacilityValuationV1> {
        let reasons = self
            .reasons
            .iter()
            .map(|value| {
                IndustryDisruptionReasonV1::from_protocol_name(value).ok_or(INPUT_DIAGNOSTIC)
            })
            .collect::<ApiResult<Vec<_>>>()?;
        IndustryDisruptionFacilityValuationV1::from_parts(
            self.facility_id,
            self.monthly_income_minor_units.0,
            self.effective_remaining_disrupted_days_milli.0,
            self.current_remaining_lost_income_minor_units.0,
            self.one_day_income_loss_minor_units.0,
            self.sixty_day_income_loss_minor_units.0,
            self.one_hundred_twenty_day_income_loss_minor_units.0,
            self.permanent_damage_minor_units.0,
            self.restart_cost_minor_units.0,
            reasons,
        )
        .map_err(|error| error.diagnostic_code())
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    projection: Option<ProjectionView>,
    revaluation: Option<RevaluationView>,
    projections: Option<Vec<CompanyProjectionView>>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            projection: None,
            revaluation: None,
            projections: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }

    fn projected(projection: &IndustryDisruptionProjectionV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            projection: Some(ProjectionView::from_domain(projection)),
            revaluation: None,
            projections: None,
            diagnostic_code: None,
        }
    }

    fn revalued(revaluation: &IndustryDisruptionRevaluationV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "REVALUED",
            projection: None,
            revaluation: Some(RevaluationView::from_domain(revaluation)),
            projections: None,
            diagnostic_code: None,
        }
    }

    fn companies(
        projections: &std::collections::BTreeMap<String, IndustryDisruptionProjectionV1>,
    ) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            projection: None,
            revaluation: None,
            projections: Some(
                projections
                    .iter()
                    .map(|(instrument_id, projection)| CompanyProjectionView {
                        instrument_id: instrument_id.clone(),
                        projection: ProjectionView::from_domain(projection),
                    })
                    .collect(),
            ),
            diagnostic_code: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionView {
    policy_version: String,
    facilities: Vec<FacilityValuationView>,
    known_current_remaining_loss_minor_units: Option<i64>,
    known_one_day_income_loss_minor_units: Option<i64>,
    known_sixty_day_income_loss_minor_units: Option<i64>,
    known_one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    known_permanent_damage_minor_units: Option<i64>,
    known_restart_cost_minor_units: Option<i64>,
    known_total_exposure_minor_units: Option<i64>,
    complete_facility_count: usize,
    all_current_remaining_loss_known: bool,
    all_scenarios_known: bool,
    all_permanent_damage_known: bool,
    all_restart_cost_known: bool,
    fully_complete: bool,
}

impl ProjectionView {
    fn from_domain(value: &IndustryDisruptionProjectionV1) -> Self {
        Self {
            policy_version: value.policy_version().to_owned(),
            facilities: value
                .facilities()
                .iter()
                .map(FacilityValuationView::from_domain)
                .collect(),
            known_current_remaining_loss_minor_units: value
                .known_current_remaining_loss_minor_units(),
            known_one_day_income_loss_minor_units: value.known_one_day_income_loss_minor_units(),
            known_sixty_day_income_loss_minor_units: value
                .known_sixty_day_income_loss_minor_units(),
            known_one_hundred_twenty_day_income_loss_minor_units: value
                .known_one_hundred_twenty_day_income_loss_minor_units(),
            known_permanent_damage_minor_units: value.known_permanent_damage_minor_units(),
            known_restart_cost_minor_units: value.known_restart_cost_minor_units(),
            known_total_exposure_minor_units: value.known_total_exposure_minor_units(),
            complete_facility_count: value.complete_facility_count(),
            all_current_remaining_loss_known: value.all_current_remaining_loss_known(),
            all_scenarios_known: value.all_scenarios_known(),
            all_permanent_damage_known: value.all_permanent_damage_known(),
            all_restart_cost_known: value.all_restart_cost_known(),
            fully_complete: value.fully_complete(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FacilityValuationView {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    effective_remaining_disrupted_days_milli: Option<i64>,
    current_remaining_lost_income_minor_units: Option<i64>,
    one_day_income_loss_minor_units: Option<i64>,
    sixty_day_income_loss_minor_units: Option<i64>,
    one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    reasons: Vec<&'static str>,
}

impl FacilityValuationView {
    fn from_domain(value: &IndustryDisruptionFacilityValuationV1) -> Self {
        Self {
            facility_id: value.facility_id().to_owned(),
            monthly_income_minor_units: value.monthly_income_minor_units(),
            effective_remaining_disrupted_days_milli: value
                .effective_remaining_disrupted_days_milli(),
            current_remaining_lost_income_minor_units: value
                .current_remaining_lost_income_minor_units(),
            one_day_income_loss_minor_units: value.one_day_income_loss_minor_units(),
            sixty_day_income_loss_minor_units: value.sixty_day_income_loss_minor_units(),
            one_hundred_twenty_day_income_loss_minor_units: value
                .one_hundred_twenty_day_income_loss_minor_units(),
            permanent_damage_minor_units: value.permanent_damage_minor_units(),
            restart_cost_minor_units: value.restart_cost_minor_units(),
            reasons: value
                .reasons()
                .iter()
                .map(|reason| reason.protocol_name())
                .collect(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RevaluationView {
    elapsed_days: i64,
    facilities: Vec<FacilityDeltaView>,
    matched_facility_count: usize,
    added_facility_count: usize,
    removed_facility_count: usize,
    complete_facility_count: usize,
    known_expected_remaining_loss_minor_units: Option<i64>,
    known_remaining_loss_delta_minor_units: Option<i64>,
    known_permanent_damage_delta_minor_units: Option<i64>,
    known_restart_cost_delta_minor_units: Option<i64>,
    known_total_delta_minor_units: Option<i64>,
    fully_complete: bool,
    duplicate_stable: bool,
}

impl RevaluationView {
    fn from_domain(value: &IndustryDisruptionRevaluationV1) -> Self {
        Self {
            elapsed_days: value.elapsed_days(),
            facilities: value
                .facilities()
                .iter()
                .map(FacilityDeltaView::from_domain)
                .collect(),
            matched_facility_count: value.matched_facility_count(),
            added_facility_count: value.added_facility_count(),
            removed_facility_count: value.removed_facility_count(),
            complete_facility_count: value.complete_facility_count(),
            known_expected_remaining_loss_minor_units: value
                .known_expected_remaining_loss_minor_units(),
            known_remaining_loss_delta_minor_units: value.known_remaining_loss_delta_minor_units(),
            known_permanent_damage_delta_minor_units: value
                .known_permanent_damage_delta_minor_units(),
            known_restart_cost_delta_minor_units: value.known_restart_cost_delta_minor_units(),
            known_total_delta_minor_units: value.known_total_delta_minor_units(),
            fully_complete: value.fully_complete(),
            duplicate_stable: value.duplicate_stable(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FacilityDeltaView {
    facility_id: String,
    kind: &'static str,
    expected_remaining_disrupted_days_milli: Option<i64>,
    remaining_disrupted_days_delta_milli: Option<i64>,
    expected_remaining_loss_minor_units: Option<i64>,
    remaining_loss_delta_minor_units: Option<i64>,
    permanent_damage_delta_minor_units: Option<i64>,
    restart_cost_delta_minor_units: Option<i64>,
    total_delta_minor_units: Option<i64>,
    income_basis_changed: bool,
    duplicate_stable: bool,
    reasons: Vec<&'static str>,
}

impl FacilityDeltaView {
    fn from_domain(value: &IndustryDisruptionFacilityDeltaV1) -> Self {
        Self {
            facility_id: value.facility_id().to_owned(),
            kind: value.kind().protocol_name(),
            expected_remaining_disrupted_days_milli: value
                .expected_remaining_disrupted_days_milli(),
            remaining_disrupted_days_delta_milli: value.remaining_disrupted_days_delta_milli(),
            expected_remaining_loss_minor_units: value.expected_remaining_loss_minor_units(),
            remaining_loss_delta_minor_units: value.remaining_loss_delta_minor_units(),
            permanent_damage_delta_minor_units: value.permanent_damage_delta_minor_units(),
            restart_cost_delta_minor_units: value.restart_cost_delta_minor_units(),
            total_delta_minor_units: value.total_delta_minor_units(),
            income_basis_changed: value.income_basis_changed(),
            duplicate_stable: value.duplicate_stable(),
            reasons: value
                .reasons()
                .iter()
                .map(|reason| reason.protocol_name())
                .collect(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyProjectionView {
    instrument_id: String,
    projection: ProjectionView,
}

fn evaluate_typed(request: RequestJson) -> Response {
    let serialize = |value: Response| value;
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: RequestJson = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: RequestJson) -> ApiResult<Response> {
    match request {
        RequestJson::Project { evidence } => {
            let evidence = evidence
                .into_iter()
                .map(FacilityEvidenceRequest::into_domain)
                .collect::<ApiResult<Vec<_>>>()?;
            let projection = project_industry_disruption_v1(&evidence)
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response::projected(&projection))
        }
        RequestJson::ProjectFromObservations { observations } => {
            let observations = observations
                .into_iter()
                .map(ObservationRequest::into_domain)
                .collect();
            let projection = project_industry_disruption_from_observations_v1(observations)
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response::projected(&projection))
        }
        RequestJson::ProjectForCompany {
            source_classification_hashes,
            classifications,
        } => {
            let classifications = classifications
                .into_iter()
                .map(ClassificationRequest::into_domain)
                .collect::<Vec<_>>();
            let projection = project_industry_disruption_for_company_v1(
                &source_classification_hashes,
                &classifications,
            )
            .map_err(|error| error.diagnostic_code())?;
            Ok(Response::projected(&projection))
        }
        RequestJson::ProjectForCompanies {
            projections,
            classifications,
        } => {
            let projections = projections
                .into_iter()
                .map(CompanyProjectionRequest::into_domain)
                .collect::<Vec<_>>();
            let classifications = classifications
                .into_iter()
                .map(ClassificationRequest::into_domain)
                .collect::<Vec<_>>();
            let result =
                project_industry_disruption_for_companies_v1(&projections, &classifications)
                    .map_err(|error| error.diagnostic_code())?;
            Ok(Response::companies(&result))
        }
        RequestJson::Revalue {
            previous,
            current,
            elapsed_days,
        } => {
            let previous = previous.into_domain()?;
            let current = current.into_domain()?;
            let revaluation = revalue_industry_disruption_v1(&previous, &current, elapsed_days)
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response::revalued(&revaluation))
        }
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"projection\":null,\"revaluation\":null,\"projections\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_industry_disruption_valuation.rs
#[path = "wire_generated/live_runtime_industry_disruption_valuation.rs"]
mod _sxb_wire_generated_live_runtime_industry_disruption_valuation;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_industry_disruption_valuation::*;
// @sxb-wire-bindings-end live_runtime_industry_disruption_valuation.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_evidence_and_revalues_it() {
        let projected = parse(&evaluate_json(
            r#"{"operation":"PROJECT","evidence":[{"facilityId":"market-a:industry-a","monthlyIncomeMinorUnits":30000,"remainingDisruptedDaysMilli":60000,"permanentDamageMinorUnits":100,"restartCostMinorUnits":200,"functional":false,"disrupted":true}]}"#,
        ));
        assert_eq!(projected["status"], "PROJECTED");
        assert_eq!(projected["projection"]["fullyComplete"], true);
        assert_eq!(
            projected["projection"]["knownTotalExposureMinorUnits"],
            60300
        );
        let policy_json =
            serde_json::to_string(&projected["projection"]["policyVersion"]).expect("policy");
        let facilities_json =
            serde_json::to_string(&projected["projection"]["facilities"]).expect("facilities");
        let projection_json =
            format!("{{\"policyVersion\":{policy_json},\"facilities\":{facilities_json}}}");
        let request = format!(
            "{{\"operation\":\"REVALUE\",\"previous\":{projection_json},\"current\":{projection_json},\"elapsedDays\":0}}"
        );
        let revalued = parse(&evaluate_json(&request));
        assert_eq!(revalued["status"], "REVALUED");
        assert_eq!(revalued["revaluation"]["duplicateStable"], true);
        assert_eq!(revalued["revaluation"]["knownTotalDeltaMinorUnits"], 0);
    }

    #[test]
    fn maps_observations_and_requires_complete_company_coverage() {
        let observations = parse(&evaluate_json(
            r#"{"operation":"PROJECT_FROM_OBSERVATIONS","observations":[{"marketId":"market-a","industryId":"industry-a","monthlyIncomeMinorUnits":30000,"remainingDisruptedDaysMilli":60000,"permanentDamageMinorUnits":null,"restartCostMinorUnits":null,"functional":false,"disrupted":true}]}"#,
        ));
        assert_eq!(observations["status"], "PROJECTED");
        assert_eq!(observations["projection"]["fullyComplete"], false);
        assert_eq!(
            observations["projection"]["facilities"][0]["facilityId"],
            "market-a:industry-a"
        );
        let missing = parse(&evaluate_json(
            r#"{"operation":"PROJECT_FOR_COMPANY","sourceClassificationHashes":["missing"],"classifications":[]}"#,
        ));
        assert_eq!(missing["status"], "INVALID_INPUT");
        assert_eq!(missing["diagnosticCode"], "SXB-DISRUPTION-COVERAGE");
    }

    #[test]
    fn projects_companies_in_stable_instrument_order() {
        let response = parse(&evaluate_json(
            r#"{"operation":"PROJECT_FOR_COMPANIES","projections":[{"instrumentId":"instrument-b","sourceClassificationHashes":["class-b"]},{"instrumentId":"instrument-a","sourceClassificationHashes":["class-a"]}],"classifications":[{"classificationHash":"class-b","observation":{"marketId":"market-b","industryId":"industry-b","monthlyIncomeMinorUnits":3000,"remainingDisruptedDaysMilli":30000,"permanentDamageMinorUnits":0,"restartCostMinorUnits":0,"functional":false,"disrupted":true}},{"classificationHash":"class-a","observation":{"marketId":"market-a","industryId":"industry-a","monthlyIncomeMinorUnits":30000,"remainingDisruptedDaysMilli":60000,"permanentDamageMinorUnits":0,"restartCostMinorUnits":0,"functional":false,"disrupted":true}}]}"#,
        ));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["projections"][0]["instrumentId"], "instrument-a");
        assert_eq!(response["projections"][1]["instrumentId"], "instrument-b");
    }

    #[test]
    fn rejects_unknown_fields_policy_and_negative_values() {
        let extra = parse(&evaluate_json(
            r#"{"operation":"PROJECT","evidence":[],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-DISRUPTION-REQUEST");
        let negative = parse(&evaluate_json(
            r#"{"operation":"PROJECT","evidence":[{"facilityId":"f","monthlyIncomeMinorUnits":-1,"remainingDisruptedDaysMilli":0,"permanentDamageMinorUnits":0,"restartCostMinorUnits":0,"functional":false,"disrupted":true}]}"#,
        ));
        assert_eq!(negative["diagnosticCode"], "SXB-DISRUPTION-NEGATIVE");
        let policy = parse(&evaluate_json(
            r#"{"operation":"REVALUE","previous":{"policyVersion":"other","facilities":[]},"current":{"policyVersion":"other","facilities":[]},"elapsedDays":0}"#,
        ));
        assert_eq!(policy["diagnosticCode"], "SXB-DISRUPTION-POLICY");
    }
}
