//! 一次性玩家 IPO 登记簿快照的严格 canonical codec。
//!
//! 本模块只负责把 `IpoApplicationBookSnapshotV1` 编成确定性的 JSON，并从 JSON
//! 通过领域构造器、快照恢复和哈希校验重建同一快照。它不执行钱包、账本、ABI、
//! live runtime 或游戏适配器动作。
//!
//! 解码顺序是：字段形状检查、集合和字节上限检查、嵌套构造器校验、应用/登记簿
//! 状态恢复，最后用重新编码结果做逐字节 canonical 检查。任何未知字段、缺失字段、
//! 重复字段、未知枚举、跨 policy 输入和非规范 JSON 都失败关闭。

use serde::{Deserialize, Serialize};

use super::{
    require_hash, require_identifier, IpoApplicationBookSnapshotV1, IpoApplicationBookV1,
    IpoApplicationSnapshotV1, IpoApplicationStatusV1, IpoApplicationSubmissionInputV1,
    IpoApplicationSubmissionV1, IpoCancellationReasonV1, IpoCancellationV1, IpoCashDestinationV1,
    IpoCashIntentKindV1, IpoCashIntentV1, IpoCashSourceV1, IpoDisclosureInputV1, IpoDisclosureV1,
    IpoError, IpoErrorCodeV1, IpoEscrowScheduleV1, IpoEscrowTrancheV1, IpoListingPlanV1,
    IpoPolicyV1, IpoPricingInputV1, IpoPricingV1, IpoRoadshowV1, IpoTrancheKindV1,
    IpoTranchePlanV1, IpoTrancheStatusV1, PlayerIpoApplicationV1,
};
use sxb_types::{Money, RatePpm};

/// 当前 IPO 登记簿快照的 schema 版本。
pub const IPO_APPLICATION_BOOK_SNAPSHOT_SCHEMA_VERSION: u32 = 1;

/// 单个 IPO 登记簿快照允许保存的最大应用数量。
pub const MAX_IPO_APPLICATION_BOOK_APPLICATIONS_V1: usize = 100_000;

/// 单个 IPO 登记簿 canonical JSON 的最大 UTF-8 字节数。
pub const MAX_IPO_APPLICATION_BOOK_SNAPSHOT_BYTES_V1: usize = 64 * 1024 * 1024;

/// 编码一个 IPO 登记簿恢复快照。
///
/// 输入快照先通过 `IpoApplicationBookV1::restore` 校验全部应用和 issuer 不变量，
/// 然后按 application ID 排序输出，确保同一领域状态只有一个 canonical 字节表示。
pub fn encode_ipo_application_book_snapshot(
    snapshot: &IpoApplicationBookSnapshotV1,
) -> Result<String, IpoError> {
    check_application_limit(snapshot.applications.len())?;
    let book = IpoApplicationBookV1::restore(snapshot.clone())?;
    let canonical = book.snapshot()?;
    let document = BookDocument::from_snapshot(&canonical)?;
    let encoded = serde_json::to_string(&document).map_err(|failure| {
        IpoError::new(
            IpoErrorCodeV1::InvalidInput,
            format!("IPO application book snapshot encoding failed: {failure}"),
        )
    })?;
    if encoded.len() > MAX_IPO_APPLICATION_BOOK_SNAPSHOT_BYTES_V1 {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "IPO application book snapshot exceeds its byte limit",
        ));
    }
    Ok(encoded)
}

/// 解码一个 IPO 登记簿 canonical 快照。
///
/// 解码成功后返回经过应用恢复、submission/disclosure/pricing/escrow 哈希校验和
/// 登记簿 issuer 约束校验的 canonical 快照。
pub fn decode_ipo_application_book_snapshot(
    source: &str,
) -> Result<IpoApplicationBookSnapshotV1, IpoError> {
    if source.is_empty() || source.len() > MAX_IPO_APPLICATION_BOOK_SNAPSHOT_BYTES_V1 {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "IPO application book snapshot is empty or exceeds its byte limit",
        ));
    }
    let document: BookDocument = serde_json::from_str(source).map_err(|failure| {
        IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            format!("IPO application book snapshot JSON decoding failed: {failure}"),
        )
    })?;
    if document.schema_version != IPO_APPLICATION_BOOK_SNAPSHOT_SCHEMA_VERSION {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "IPO application book snapshot schema version is not supported",
        ));
    }
    check_policy(&document.policy_id, document.policy_version)?;
    check_application_limit(document.applications.len())?;

    let applications = document
        .applications
        .iter()
        .map(decode_application)
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = IpoApplicationBookSnapshotV1 {
        applications,
        state_hash: document.state_hash,
    };
    let book = IpoApplicationBookV1::restore(snapshot)?;
    let canonical = book.snapshot()?;
    if encode_ipo_application_book_snapshot(&canonical)? != source {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "IPO application book snapshot is not in canonical JSON form",
        ));
    }
    Ok(canonical)
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BookDocument {
    schema_version: u32,
    policy_id: String,
    policy_version: u32,
    applications: Vec<ApplicationDocument>,
    state_hash: String,
}

impl BookDocument {
    fn from_snapshot(snapshot: &IpoApplicationBookSnapshotV1) -> Result<Self, IpoError> {
        let policy = IpoPolicyV1::stage5_v1();
        Ok(Self {
            schema_version: IPO_APPLICATION_BOOK_SNAPSHOT_SCHEMA_VERSION,
            policy_id: policy.policy_id().to_owned(),
            policy_version: policy.version(),
            applications: snapshot
                .applications
                .iter()
                .map(ApplicationDocument::from_snapshot)
                .collect::<Result<_, _>>()?,
            state_hash: snapshot.state_hash.clone(),
        })
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ApplicationDocument {
    submission: SubmissionDocument,
    status: String,
    roadshow: Option<RoadshowDocument>,
    listing_plan: Option<ListingPlanDocument>,
    listing_day: Option<u64>,
    listing_applied_amount_minor_units: Option<i64>,
    escrow: Option<EscrowDocument>,
    cancellation: Option<CancellationDocument>,
    last_game_day: u64,
    state_hash: String,
}

impl ApplicationDocument {
    fn from_snapshot(snapshot: &IpoApplicationSnapshotV1) -> Result<Self, IpoError> {
        Ok(Self {
            submission: SubmissionDocument::from_value(&snapshot.submission),
            status: snapshot.status.persisted_name().to_owned(),
            roadshow: snapshot.roadshow.as_ref().map(RoadshowDocument::from_value),
            listing_plan: snapshot
                .listing_plan
                .as_ref()
                .map(ListingPlanDocument::from_value)
                .transpose()?,
            listing_day: snapshot.listing_day,
            listing_applied_amount_minor_units: snapshot
                .listing_applied_amount
                .map(Money::minor_units),
            escrow: snapshot
                .escrow
                .as_ref()
                .map(EscrowDocument::from_value)
                .transpose()?,
            cancellation: snapshot
                .cancellation
                .as_ref()
                .map(CancellationDocument::from_value),
            last_game_day: snapshot.last_game_day,
            state_hash: snapshot.state_hash.clone(),
        })
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SubmissionDocument {
    application_id: String,
    player_id: String,
    company_id: String,
    instrument_id: String,
    policy_id: String,
    policy_version: u32,
    submitted_day: u64,
    disclosure: DisclosureDocument,
    submission_hash: String,
}

impl SubmissionDocument {
    fn from_value(value: &IpoApplicationSubmissionV1) -> Self {
        Self {
            application_id: value.application_id().to_owned(),
            player_id: value.player_id().to_owned(),
            company_id: value.company_id().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            policy_id: value.policy().policy_id().to_owned(),
            policy_version: value.policy().version(),
            submitted_day: value.submitted_day(),
            disclosure: DisclosureDocument::from_value(value.disclosure()),
            submission_hash: value.submission_hash().to_owned(),
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DisclosureDocument {
    disclosure_id: String,
    company_id: String,
    disclosure_version: u32,
    as_of_day: u64,
    asset_basis_id: String,
    asset_basis_hash: String,
    asset_count: u32,
    operating_history_days: u32,
    base_revenue_minor_units: i64,
    base_profit_minor_units: i64,
    asset_coverage_ppm: i64,
    material_events_open: bool,
    obligations_clear: bool,
    disclosure_hash: String,
}

impl DisclosureDocument {
    fn from_value(value: &IpoDisclosureV1) -> Self {
        Self {
            disclosure_id: value.disclosure_id().to_owned(),
            company_id: value.company_id().to_owned(),
            disclosure_version: value.disclosure_version(),
            as_of_day: value.as_of_day(),
            asset_basis_id: value.asset_basis_id().to_owned(),
            asset_basis_hash: value.asset_basis_hash().to_owned(),
            asset_count: value.asset_count(),
            operating_history_days: value.operating_history_days(),
            base_revenue_minor_units: value.base_revenue().minor_units(),
            base_profit_minor_units: value.base_profit().minor_units(),
            asset_coverage_ppm: value.asset_coverage().ppm(),
            material_events_open: value.material_events_open(),
            obligations_clear: value.obligations_clear(),
            disclosure_hash: value.disclosure_hash().to_owned(),
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RoadshowDocument {
    request_id: String,
    start_day: u64,
    end_day: u64,
    roadshow_hash: String,
}

impl RoadshowDocument {
    fn from_value(value: &IpoRoadshowV1) -> Self {
        Self {
            request_id: value.request_id().to_owned(),
            start_day: value.start_day(),
            end_day: value.end_day(),
            roadshow_hash: value.roadshow_hash().to_owned(),
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ListingPlanDocument {
    plan_id: String,
    action_id: String,
    application_id: String,
    company_id: String,
    instrument_id: String,
    policy_id: String,
    policy_version: u32,
    pricing: PricingDocument,
    founder_immediate_intent: CashIntentDocument,
    plan_hash: String,
}

impl ListingPlanDocument {
    fn from_value(value: &IpoListingPlanV1) -> Result<Self, IpoError> {
        Ok(Self {
            plan_id: value.plan_id().to_owned(),
            action_id: value.action_id().to_owned(),
            application_id: value.application_id().to_owned(),
            company_id: value.company_id().to_owned(),
            instrument_id: value.instrument_id().to_owned(),
            policy_id: value.policy().policy_id().to_owned(),
            policy_version: value.policy().version(),
            pricing: PricingDocument::from_value(value.pricing()),
            founder_immediate_intent: CashIntentDocument::from_value(
                value.founder_immediate_intent(),
            ),
            plan_hash: value.plan_hash().to_owned(),
        })
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PricingDocument {
    request_id: String,
    price_day: u64,
    disclosure_id: String,
    disclosure_hash: String,
    approved_fair_price_minor_units: i64,
    issue_price_per_share_minor_units: i64,
    total_shares: u64,
    public_float_shares: u64,
    float_ppm: i64,
    gross_proceeds_minor_units: i64,
    underwriting_fee_minor_units: i64,
    net_proceeds_minor_units: i64,
    founder_immediate_minor_units: i64,
    tranche_90_amount_minor_units: i64,
    tranche_180_amount_minor_units: i64,
    pricing_hash: String,
}

impl PricingDocument {
    fn from_value(value: &IpoPricingV1) -> Self {
        Self {
            request_id: value.request_id().to_owned(),
            price_day: value.price_day(),
            disclosure_id: value.disclosure_id().to_owned(),
            disclosure_hash: value.disclosure_hash().to_owned(),
            approved_fair_price_minor_units: value.approved_fair_price_per_share().minor_units(),
            issue_price_per_share_minor_units: value.issue_price_per_share().minor_units(),
            total_shares: value.total_shares(),
            public_float_shares: value.public_float_shares(),
            float_ppm: value.float_ppm().ppm(),
            gross_proceeds_minor_units: value.gross_proceeds().minor_units(),
            underwriting_fee_minor_units: value.underwriting_fee().minor_units(),
            net_proceeds_minor_units: value.net_proceeds().minor_units(),
            founder_immediate_minor_units: value.founder_immediate().minor_units(),
            tranche_90_amount_minor_units: value.tranche_90_amount().minor_units(),
            tranche_180_amount_minor_units: value.tranche_180_amount().minor_units(),
            pricing_hash: value.pricing_hash().to_owned(),
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CashIntentDocument {
    intent_id: String,
    claim_id: String,
    action_id: String,
    kind: String,
    source: String,
    destination: String,
    amount_minor_units: i64,
    created_day: u64,
    intent_hash: String,
}

impl CashIntentDocument {
    fn from_value(value: &IpoCashIntentV1) -> Self {
        Self {
            intent_id: value.intent_id().to_owned(),
            claim_id: value.claim_id().to_owned(),
            action_id: value.action_id().to_owned(),
            kind: value.kind().persisted_name().to_owned(),
            source: value.source().persisted_name().to_owned(),
            destination: value.destination().persisted_name().to_owned(),
            amount_minor_units: value.amount().minor_units(),
            created_day: value.created_day(),
            intent_hash: value.intent_hash().to_owned(),
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EscrowDocument {
    application_id: String,
    plan_id: String,
    initial_balance_minor_units: i64,
    released_total_minor_units: i64,
    tranche_90: TrancheDocument,
    tranche_180: TrancheDocument,
    schedule_hash: String,
}

impl EscrowDocument {
    fn from_value(value: &IpoEscrowScheduleV1) -> Result<Self, IpoError> {
        Ok(Self {
            application_id: value.application_id.clone(),
            plan_id: value.plan_id.clone(),
            initial_balance_minor_units: value.initial_balance.minor_units(),
            released_total_minor_units: value.released_total.minor_units(),
            tranche_90: TrancheDocument::from_value(&value.tranche_90)?,
            tranche_180: TrancheDocument::from_value(&value.tranche_180)?,
            schedule_hash: value.schedule_hash.clone(),
        })
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TrancheDocument {
    plan: TranchePlanDocument,
    status: String,
    release_request_id: Option<String>,
    release_evidence_hash: Option<String>,
    intent: Option<CashIntentDocument>,
    applied_day: Option<u64>,
}

impl TrancheDocument {
    fn from_value(value: &IpoEscrowTrancheV1) -> Result<Self, IpoError> {
        Ok(Self {
            plan: TranchePlanDocument::from_value(&value.plan)?,
            status: value.status.persisted_name().to_owned(),
            release_request_id: value.release_request_id.clone(),
            release_evidence_hash: value.release_evidence_hash.clone(),
            intent: value.intent.as_ref().map(CashIntentDocument::from_value),
            applied_day: value.applied_day,
        })
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TranchePlanDocument {
    kind: String,
    offset_days: u64,
    amount_minor_units: i64,
    claim_id: String,
    plan_hash: String,
}

impl TranchePlanDocument {
    fn from_value(value: &IpoTranchePlanV1) -> Result<Self, IpoError> {
        Ok(Self {
            kind: value.kind.persisted_name().to_owned(),
            offset_days: value.offset_days,
            amount_minor_units: value.amount.minor_units(),
            claim_id: value.claim_id.clone(),
            plan_hash: value.compute_hash()?,
        })
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CancellationDocument {
    request_id: String,
    game_day: u64,
    reason: String,
    cancellation_hash: String,
}

impl CancellationDocument {
    fn from_value(value: &IpoCancellationV1) -> Self {
        Self {
            request_id: value.request_id().to_owned(),
            game_day: value.game_day(),
            reason: value.reason().persisted_name().to_owned(),
            cancellation_hash: value.cancellation_hash().to_owned(),
        }
    }
}

fn decode_application(
    document: &ApplicationDocument,
) -> Result<IpoApplicationSnapshotV1, IpoError> {
    let status = parse_application_status(&document.status)?;
    let submission = decode_submission(&document.submission)?;
    let disclosure = submission.disclosure();
    let policy = submission.policy();
    let roadshow = document
        .roadshow
        .as_ref()
        .map(|value| decode_roadshow(value, policy))
        .transpose()?;
    let listing_plan = document
        .listing_plan
        .as_ref()
        .map(|value| {
            let roadshow = roadshow
                .as_ref()
                .ok_or_else(|| corrupted("IPO listing plan is present without a roadshow"))?;
            decode_listing_plan(value, &submission, disclosure, policy, roadshow.end_day())
        })
        .transpose()?;
    let escrow = document
        .escrow
        .as_ref()
        .map(|value| {
            let plan = listing_plan
                .as_ref()
                .ok_or_else(|| corrupted("IPO escrow is present without a listing plan"))?;
            decode_escrow(value, plan, &submission)
        })
        .transpose()?;
    let cancellation = document
        .cancellation
        .as_ref()
        .map(decode_cancellation)
        .transpose()?;
    let listing_applied_amount = document
        .listing_applied_amount_minor_units
        .map(Money::from_minor_units);
    let snapshot = IpoApplicationSnapshotV1 {
        submission,
        status,
        roadshow,
        listing_plan,
        listing_day: document.listing_day,
        listing_applied_amount,
        escrow,
        cancellation,
        last_game_day: document.last_game_day,
        state_hash: document.state_hash.clone(),
    };
    PlayerIpoApplicationV1::restore(snapshot.clone())?;
    Ok(snapshot)
}

fn decode_submission(
    document: &SubmissionDocument,
) -> Result<IpoApplicationSubmissionV1, IpoError> {
    check_policy(&document.policy_id, document.policy_version)?;
    let disclosure = decode_disclosure(&document.disclosure)?;
    let value = IpoApplicationSubmissionV1::new(IpoApplicationSubmissionInputV1 {
        application_id: document.application_id.clone(),
        player_id: document.player_id.clone(),
        company_id: document.company_id.clone(),
        instrument_id: document.instrument_id.clone(),
        policy_id: document.policy_id.clone(),
        policy_version: document.policy_version,
        submitted_day: document.submitted_day,
        disclosure,
    })?;
    if value.submission_hash() != document.submission_hash {
        return Err(corrupted("IPO submission hash does not match its payload"));
    }
    Ok(value)
}

fn decode_disclosure(document: &DisclosureDocument) -> Result<IpoDisclosureV1, IpoError> {
    let coverage = RatePpm::from_ppm(document.asset_coverage_ppm).map_err(|error| {
        IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            format!("IPO disclosure coverage is invalid: {error}"),
        )
    })?;
    let value = IpoDisclosureV1::new(IpoDisclosureInputV1 {
        disclosure_id: document.disclosure_id.clone(),
        company_id: document.company_id.clone(),
        disclosure_version: document.disclosure_version,
        as_of_day: document.as_of_day,
        asset_basis_id: document.asset_basis_id.clone(),
        asset_basis_hash: document.asset_basis_hash.clone(),
        asset_count: document.asset_count,
        operating_history_days: document.operating_history_days,
        base_revenue: Money::from_minor_units(document.base_revenue_minor_units),
        base_profit: Money::from_minor_units(document.base_profit_minor_units),
        asset_coverage: coverage,
        material_events_open: document.material_events_open,
        obligations_clear: document.obligations_clear,
    })?;
    if value.disclosure_hash() != document.disclosure_hash {
        return Err(corrupted("IPO disclosure hash does not match its payload"));
    }
    Ok(value)
}

fn decode_roadshow(
    document: &RoadshowDocument,
    policy: IpoPolicyV1,
) -> Result<IpoRoadshowV1, IpoError> {
    let value = IpoRoadshowV1::new(document.request_id.clone(), document.start_day, policy)?;
    if value.end_day() != document.end_day || value.roadshow_hash() != document.roadshow_hash {
        return Err(corrupted("IPO roadshow does not match its derived fields"));
    }
    Ok(value)
}

fn decode_listing_plan(
    document: &ListingPlanDocument,
    submission: &IpoApplicationSubmissionV1,
    disclosure: &IpoDisclosureV1,
    policy: IpoPolicyV1,
    roadshow_end_day: u64,
) -> Result<IpoListingPlanV1, IpoError> {
    if document.application_id != submission.application_id()
        || document.company_id != submission.company_id()
        || document.instrument_id != submission.instrument_id()
    {
        return Err(corrupted("IPO listing plan issuer identity mismatch"));
    }
    check_policy(&document.policy_id, document.policy_version)?;
    let pricing = decode_pricing(&document.pricing, disclosure, policy, roadshow_end_day)?;
    let plan = IpoListingPlanV1::new(
        &document.application_id,
        &document.company_id,
        &document.instrument_id,
        policy,
        pricing,
    )?;
    if plan.plan_id() != document.plan_id
        || plan.action_id() != document.action_id
        || plan.plan_hash() != document.plan_hash
    {
        return Err(corrupted("IPO listing plan hash or identity mismatch"));
    }
    let intent = decode_intent(
        &document.founder_immediate_intent,
        submission.application_id(),
        plan.plan_id(),
        Some(IpoCashIntentKindV1::FounderImmediate),
    )?;
    if intent != *plan.founder_immediate_intent() {
        return Err(corrupted(
            "IPO founder intent does not match the listing plan",
        ));
    }
    Ok(plan)
}

fn decode_pricing(
    document: &PricingDocument,
    disclosure: &IpoDisclosureV1,
    policy: IpoPolicyV1,
    roadshow_end_day: u64,
) -> Result<IpoPricingV1, IpoError> {
    if document.price_day != roadshow_end_day {
        return Err(corrupted(
            "IPO pricing day does not match the roadshow end day",
        ));
    }
    let float = RatePpm::from_ppm(document.float_ppm).map_err(|error| {
        IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            format!("IPO float ratio is invalid: {error}"),
        )
    })?;
    let value = IpoPricingV1::new(
        IpoPricingInputV1 {
            request_id: document.request_id.clone(),
            price_day: document.price_day,
            disclosure_id: document.disclosure_id.clone(),
            disclosure_hash: document.disclosure_hash.clone(),
            approved_fair_price_per_share: Money::from_minor_units(
                document.approved_fair_price_minor_units,
            ),
            total_shares: document.total_shares,
            float_ppm: float,
        },
        disclosure,
        roadshow_end_day,
        policy,
    )?;
    if value.request_id() != document.request_id
        || value.price_day() != document.price_day
        || value.disclosure_id() != document.disclosure_id
        || value.disclosure_hash() != document.disclosure_hash
        || value.approved_fair_price_per_share().minor_units()
            != document.approved_fair_price_minor_units
        || value.issue_price_per_share().minor_units() != document.issue_price_per_share_minor_units
        || value.total_shares() != document.total_shares
        || value.public_float_shares() != document.public_float_shares
        || value.float_ppm().ppm() != document.float_ppm
        || value.gross_proceeds().minor_units() != document.gross_proceeds_minor_units
        || value.underwriting_fee().minor_units() != document.underwriting_fee_minor_units
        || value.net_proceeds().minor_units() != document.net_proceeds_minor_units
        || value.founder_immediate().minor_units() != document.founder_immediate_minor_units
        || value.tranche_90_amount().minor_units() != document.tranche_90_amount_minor_units
        || value.tranche_180_amount().minor_units() != document.tranche_180_amount_minor_units
        || value.pricing_hash() != document.pricing_hash
    {
        return Err(corrupted("IPO pricing does not match its derived fields"));
    }
    Ok(value)
}

fn decode_escrow(
    document: &EscrowDocument,
    plan: &IpoListingPlanV1,
    submission: &IpoApplicationSubmissionV1,
) -> Result<IpoEscrowScheduleV1, IpoError> {
    if document.application_id != submission.application_id() || document.plan_id != plan.plan_id()
    {
        return Err(corrupted("IPO escrow identity mismatch"));
    }
    let mut value = IpoEscrowScheduleV1::new(plan, submission.application_id())?;
    value.initial_balance = Money::from_minor_units(document.initial_balance_minor_units);
    value.released_total = Money::from_minor_units(document.released_total_minor_units);
    value.tranche_90 = decode_tranche(
        &document.tranche_90,
        IpoTrancheKindV1::Day90,
        submission.application_id(),
        plan,
    )?;
    value.tranche_180 = decode_tranche(
        &document.tranche_180,
        IpoTrancheKindV1::Day180,
        submission.application_id(),
        plan,
    )?;
    value.schedule_hash = document.schedule_hash.clone();
    value.validate(plan)?;
    Ok(value)
}

fn decode_tranche(
    document: &TrancheDocument,
    expected_kind: IpoTrancheKindV1,
    application_id: &str,
    plan: &IpoListingPlanV1,
) -> Result<IpoEscrowTrancheV1, IpoError> {
    let kind = parse_tranche_kind(&document.plan.kind)?;
    if kind != expected_kind {
        return Err(corrupted("IPO escrow tranche kind mismatch"));
    }
    let amount = Money::from_minor_units(document.plan.amount_minor_units);
    let tranche_plan = IpoTranchePlanV1::new(
        kind,
        document.plan.offset_days,
        amount,
        application_id,
        plan.plan_id(),
    )?;
    if tranche_plan.claim_id != document.plan.claim_id
        || tranche_plan.compute_hash()? != document.plan.plan_hash
    {
        return Err(corrupted(
            "IPO tranche plan does not match its derived fields",
        ));
    }
    let intent = document
        .intent
        .as_ref()
        .map(|value| {
            let decoded = decode_intent(
                value,
                application_id,
                plan.plan_id(),
                Some(intent_kind_for_tranche(kind)),
            )?;
            if decoded.action_id() != plan.action_id() {
                return Err(corrupted("IPO tranche intent action mismatch"));
            }
            Ok(decoded)
        })
        .transpose()?;
    if let (Some(applied_day), Some(intent)) = (document.applied_day, intent.as_ref()) {
        if applied_day < intent.created_day() {
            return Err(corrupted(
                "IPO tranche applied day predates its release intent",
            ));
        }
    }
    let status = parse_tranche_status(&document.status)?;
    let release_request_id = document
        .release_request_id
        .clone()
        .map(|value| require_identifier(value, "releaseRequestId", 128))
        .transpose()?;
    let release_evidence_hash = document
        .release_evidence_hash
        .clone()
        .map(|value| require_hash(value, "releaseEvidenceHash"))
        .transpose()?;
    let value = IpoEscrowTrancheV1 {
        plan: tranche_plan,
        status,
        release_request_id,
        release_evidence_hash,
        intent,
        applied_day: document.applied_day,
    };
    value.validate()?;
    Ok(value)
}

fn decode_cancellation(document: &CancellationDocument) -> Result<IpoCancellationV1, IpoError> {
    let reason = parse_cancellation_reason(&document.reason)?;
    let value = IpoCancellationV1::new(document.request_id.clone(), document.game_day, reason)?;
    if value.cancellation_hash() != document.cancellation_hash {
        return Err(corrupted(
            "IPO cancellation hash does not match its payload",
        ));
    }
    Ok(value)
}

fn decode_intent(
    document: &CashIntentDocument,
    application_id: &str,
    plan_id: &str,
    expected_kind: Option<IpoCashIntentKindV1>,
) -> Result<IpoCashIntentV1, IpoError> {
    let kind = parse_intent_kind(&document.kind)?;
    if let Some(expected) = expected_kind {
        if kind != expected {
            return Err(corrupted("IPO cash intent kind mismatch"));
        }
    }
    let source = parse_cash_source(&document.source)?;
    let destination = parse_cash_destination(&document.destination)?;
    let action_id = document.action_id.clone();
    let value = match kind {
        IpoCashIntentKindV1::FounderImmediate => {
            if source != IpoCashSourceV1::SubscriptionProceeds {
                return Err(corrupted("IPO founder intent source mismatch"));
            }
            IpoCashIntentV1::founder_immediate(
                application_id,
                plan_id,
                &action_id,
                Money::from_minor_units(document.amount_minor_units),
                document.created_day,
            )?
        }
        IpoCashIntentKindV1::Tranche90 | IpoCashIntentKindV1::Tranche180 => {
            if source != IpoCashSourceV1::CompanyEscrow {
                return Err(corrupted("IPO tranche intent source mismatch"));
            }
            IpoCashIntentV1::tranche_release(
                application_id,
                plan_id,
                &action_id,
                kind,
                Money::from_minor_units(document.amount_minor_units),
                document.created_day,
            )?
        }
    };
    if destination != IpoCashDestinationV1::FounderFleetWallet
        || value.intent_id() != document.intent_id
        || value.claim_id() != document.claim_id
        || value.action_id() != document.action_id
        || value.kind() != kind
        || value.source() != source
        || value.destination() != destination
        || value.amount().minor_units() != document.amount_minor_units
        || value.created_day() != document.created_day
        || value.intent_hash() != document.intent_hash
    {
        return Err(corrupted(
            "IPO cash intent does not match its derived fields",
        ));
    }
    Ok(value)
}

fn intent_kind_for_tranche(kind: IpoTrancheKindV1) -> IpoCashIntentKindV1 {
    match kind {
        IpoTrancheKindV1::Day90 => IpoCashIntentKindV1::Tranche90,
        IpoTrancheKindV1::Day180 => IpoCashIntentKindV1::Tranche180,
    }
}

fn parse_application_status(value: &str) -> Result<IpoApplicationStatusV1, IpoError> {
    match value {
        "CANDIDATE" => Ok(IpoApplicationStatusV1::Candidate),
        "ROADSHOW" => Ok(IpoApplicationStatusV1::Roadshow),
        "LISTING_PREPARED" => Ok(IpoApplicationStatusV1::ListingPrepared),
        "LISTED" => Ok(IpoApplicationStatusV1::Listed),
        "CANCELLED" => Ok(IpoApplicationStatusV1::Cancelled),
        "EXPIRED" => Ok(IpoApplicationStatusV1::Expired),
        _ => Err(corrupted("unknown IPO application status")),
    }
}

fn parse_tranche_kind(value: &str) -> Result<IpoTrancheKindV1, IpoError> {
    match value {
        "T90" => Ok(IpoTrancheKindV1::Day90),
        "T180" => Ok(IpoTrancheKindV1::Day180),
        _ => Err(corrupted("unknown IPO tranche kind")),
    }
}

fn parse_tranche_status(value: &str) -> Result<IpoTrancheStatusV1, IpoError> {
    match value {
        "LOCKED" => Ok(IpoTrancheStatusV1::Locked),
        "RELEASE_PREPARED" => Ok(IpoTrancheStatusV1::ReleasePrepared),
        "RELEASED" => Ok(IpoTrancheStatusV1::Released),
        _ => Err(corrupted("unknown IPO tranche status")),
    }
}

fn parse_cancellation_reason(value: &str) -> Result<IpoCancellationReasonV1, IpoError> {
    match value {
        "PLAYER_REQUESTED" => Ok(IpoCancellationReasonV1::PlayerRequested),
        "ASSET_BACKING_FAILED" => Ok(IpoCancellationReasonV1::AssetBackingFailed),
        "PRICING_REJECTED" => Ok(IpoCancellationReasonV1::PricingRejected),
        "APPLICATION_FAILED" => Ok(IpoCancellationReasonV1::ApplicationFailed),
        _ => Err(corrupted("unknown IPO cancellation reason")),
    }
}

fn parse_intent_kind(value: &str) -> Result<IpoCashIntentKindV1, IpoError> {
    match value {
        "FOUNDER_IMMEDIATE" => Ok(IpoCashIntentKindV1::FounderImmediate),
        "TRANCHE_90" => Ok(IpoCashIntentKindV1::Tranche90),
        "TRANCHE_180" => Ok(IpoCashIntentKindV1::Tranche180),
        _ => Err(corrupted("unknown IPO cash intent kind")),
    }
}

fn parse_cash_source(value: &str) -> Result<IpoCashSourceV1, IpoError> {
    match value {
        "SUBSCRIPTION_PROCEEDS" => Ok(IpoCashSourceV1::SubscriptionProceeds),
        "COMPANY_ESCROW" => Ok(IpoCashSourceV1::CompanyEscrow),
        _ => Err(corrupted("unknown IPO cash source")),
    }
}

fn parse_cash_destination(value: &str) -> Result<IpoCashDestinationV1, IpoError> {
    match value {
        "FOUNDER_FLEET_WALLET" => Ok(IpoCashDestinationV1::FounderFleetWallet),
        _ => Err(corrupted("unknown IPO cash destination")),
    }
}

fn check_policy(policy_id: &str, policy_version: u32) -> Result<(), IpoError> {
    let policy = IpoPolicyV1::stage5_v1();
    if policy_id != policy.policy_id() || policy_version != policy.version() {
        return Err(IpoError::new(
            IpoErrorCodeV1::UnsupportedPolicy,
            "IPO snapshot policy does not match ipo-backing-v1",
        ));
    }
    Ok(())
}

fn check_application_limit(count: usize) -> Result<(), IpoError> {
    if count > MAX_IPO_APPLICATION_BOOK_APPLICATIONS_V1 {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "IPO application book contains too many applications",
        ));
    }
    Ok(())
}

fn corrupted(diagnostic: impl Into<String>) -> IpoError {
    IpoError::new(IpoErrorCodeV1::CorruptedSnapshot, diagnostic)
}

#[cfg(test)]
mod tests {
    use super::{check_application_limit, check_policy, MAX_IPO_APPLICATION_BOOK_APPLICATIONS_V1};

    #[test]
    fn collection_limit_and_policy_boundary_are_fail_closed() {
        assert!(check_application_limit(MAX_IPO_APPLICATION_BOOK_APPLICATIONS_V1).is_ok());
        assert!(check_application_limit(MAX_IPO_APPLICATION_BOOK_APPLICATIONS_V1 + 1).is_err());
        assert!(check_policy("ipo-backing-v1", 1).is_ok());
        assert!(check_policy("ipo-backing-v1", 2).is_err());
        assert!(check_policy("other-policy", 1).is_err());
    }
}
