//! 停产基线原始事实账。
//!
//! 本模块只保存最近一次完整扫描的原始设施证据、观察日与规范哈希，不计算停产估值或
//! 重估差分；估值公式仍由外层 `sxb-application` 持有。

use crate::{CompanyDayError, CompanyDayErrorCodeV1};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeSet;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};

/// 空停产基线使用的哨兵游戏日。
pub const EMPTY_INDUSTRY_DISRUPTION_GAME_DAY_V1: i64 = -1;

const FACILITY_IDENTIFIER_LIMIT_V1: usize = 256;
const FACILITY_HASH_DOMAIN_V1: &str = "SXB_INDUSTRY_DISRUPTION_FACILITY_EVIDENCE_V1";
const OBSERVATION_SET_HASH_DOMAIN_V1: &str = "SXB_INDUSTRY_DISRUPTION_OBSERVATION_SET_V1";
const LEDGER_HASH_DOMAIN_V1: &str = "SXB_INDUSTRY_DISRUPTION_LEDGER_V1";

/// 单个设施的停产原始证据。
///
/// 所有缺失金额和期限都保持 `None`，不会静默转换为零。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionFacilityEvidenceV1 {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    remaining_disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

impl IndustryDisruptionFacilityEvidenceV1 {
    /// 创建一条经过校验的设施原始证据。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        facility_id: String,
        monthly_income_minor_units: Option<i64>,
        remaining_disrupted_days_milli: Option<i64>,
        permanent_damage_minor_units: Option<i64>,
        restart_cost_minor_units: Option<i64>,
        functional: bool,
        disrupted: bool,
    ) -> Result<Self, CompanyDayError> {
        Ok(Self {
            facility_id: require_identifier(facility_id, "facilityId")?,
            monthly_income_minor_units: require_non_negative(
                monthly_income_minor_units,
                "monthlyIncomeMinorUnits",
            )?,
            remaining_disrupted_days_milli: require_non_negative(
                remaining_disrupted_days_milli,
                "remainingDisruptedDaysMilli",
            )?,
            permanent_damage_minor_units: require_non_negative(
                permanent_damage_minor_units,
                "permanentDamageMinorUnits",
            )?,
            restart_cost_minor_units: require_non_negative(
                restart_cost_minor_units,
                "restartCostMinorUnits",
            )?,
            functional,
            disrupted,
        })
    }

    /// 返回稳定设施标识。
    #[must_use]
    pub fn facility_id(&self) -> &str {
        &self.facility_id
    }

    /// 返回可选月收入，单位为万分之一信用点。
    #[must_use]
    pub const fn monthly_income_minor_units(&self) -> Option<i64> {
        self.monthly_income_minor_units
    }

    /// 返回可选剩余停产期限，单位为千分之一日。
    #[must_use]
    pub const fn remaining_disrupted_days_milli(&self) -> Option<i64> {
        self.remaining_disrupted_days_milli
    }

    /// 返回可选永久损伤金额，单位为万分之一信用点。
    #[must_use]
    pub const fn permanent_damage_minor_units(&self) -> Option<i64> {
        self.permanent_damage_minor_units
    }

    /// 返回可选重启成本，单位为万分之一信用点。
    #[must_use]
    pub const fn restart_cost_minor_units(&self) -> Option<i64> {
        self.restart_cost_minor_units
    }

    /// 返回设施功能正常证据。
    #[must_use]
    pub const fn functional(&self) -> bool {
        self.functional
    }

    /// 返回设施停产证据。
    #[must_use]
    pub const fn disrupted(&self) -> bool {
        self.disrupted
    }

    /// 计算规范设施证据哈希。
    pub fn evidence_hash(&self) -> Result<String, CompanyDayError> {
        let mut writer = writer(FACILITY_HASH_DOMAIN_V1)?;
        text(&mut writer, &self.facility_id)?;
        optional_long(&mut writer, self.monthly_income_minor_units)?;
        optional_long(&mut writer, self.remaining_disrupted_days_milli)?;
        optional_long(&mut writer, self.permanent_damage_minor_units)?;
        optional_long(&mut writer, self.restart_cost_minor_units)?;
        text(&mut writer, &self.functional.to_string())?;
        text(&mut writer, &self.disrupted.to_string())?;
        Ok(writer.finish_hex())
    }
}

/// 最近一次完整扫描的停产基线原始事实账。
///
/// 非空账按 `facilityId` 严格升序保存；空账以 `lastGameDay = -1`、空观察哈希和零设施表示。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionLedgerSnapshotV1 {
    last_game_day: i64,
    observation_hash: String,
    facilities: Vec<IndustryDisruptionFacilityEvidenceV1>,
    state_hash: String,
}

impl IndustryDisruptionLedgerSnapshotV1 {
    /// 创建一条非空日期的完整停产基线。
    pub fn new(
        last_game_day: i64,
        mut facilities: Vec<IndustryDisruptionFacilityEvidenceV1>,
    ) -> Result<Self, CompanyDayError> {
        if last_game_day < 0 {
            return Err(invalid_input("lastGameDay must be non-negative"));
        }
        facilities.sort_by(|left, right| left.facility_id.cmp(&right.facility_id));
        let mut seen = BTreeSet::new();
        for facility in &facilities {
            if !seen.insert(facility.facility_id.as_str()) {
                return Err(invalid_input(format!(
                    "duplicate disruption facility identity: {}",
                    facility.facility_id
                )));
            }
        }
        let observation_hash = observation_set_hash(last_game_day, &facilities)?;
        let state_hash = ledger_hash(last_game_day, &observation_hash, &facilities)?;
        Ok(Self {
            last_game_day,
            observation_hash,
            facilities,
            state_hash,
        })
    }

    /// 创建尚未观察停产基线的空账。
    pub fn empty() -> Result<Self, CompanyDayError> {
        let facilities = Vec::new();
        let observation_hash = String::new();
        let state_hash = ledger_hash(
            EMPTY_INDUSTRY_DISRUPTION_GAME_DAY_V1,
            &observation_hash,
            &facilities,
        )?;
        Ok(Self {
            last_game_day: EMPTY_INDUSTRY_DISRUPTION_GAME_DAY_V1,
            observation_hash,
            facilities,
            state_hash,
        })
    }

    /// 返回最近一次完整观察日；空账返回 `-1`。
    #[must_use]
    pub const fn last_game_day(&self) -> i64 {
        self.last_game_day
    }

    /// 返回完整观察集合的规范哈希；空账返回空串。
    #[must_use]
    pub fn observation_hash(&self) -> &str {
        &self.observation_hash
    }

    /// 返回按设施标识升序排列的原始证据。
    #[must_use]
    pub fn facilities(&self) -> &[IndustryDisruptionFacilityEvidenceV1] {
        &self.facilities
    }

    /// 判断是否尚未记录任何停产基线。
    #[must_use]
    pub const fn is_empty(&self) -> bool {
        self.last_game_day < 0
    }

    /// 返回基线规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 编码停产基线规范 JSON。
pub fn encode_industry_disruption_ledger(
    snapshot: &IndustryDisruptionLedgerSnapshotV1,
) -> Result<String, CompanyDayError> {
    let document = LedgerJson::from(snapshot);
    serde_json::to_string(&document).map_err(|failure| {
        CompanyDayError::new(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("industry disruption ledger encoding failed: {failure}"),
        )
    })
}

/// 解码并校验停产基线 JSON，拒绝乱序、重复、负值、未知字段和哈希不匹配。
pub fn decode_industry_disruption_ledger(
    source: &str,
) -> Result<IndustryDisruptionLedgerSnapshotV1, CompanyDayError> {
    let document: LedgerJson = serde_json::from_str(source).map_err(|failure| {
        CompanyDayError::new(
            CompanyDayErrorCodeV1::SnapshotCorrupt,
            format!("industry disruption ledger decoding failed: {failure}"),
        )
    })?;
    let snapshot = decode_document(document)?;
    if encode_industry_disruption_ledger(&snapshot)? != source {
        return Err(corrupted(
            "industry disruption ledger JSON is not canonical",
        ));
    }
    Ok(snapshot)
}

/// 把停产基线账本编码为版本化二进制快照。
pub fn encode_industry_disruption_ledger_binary(
    snapshot: &IndustryDisruptionLedgerSnapshotV1,
) -> Result<Vec<u8>, CompanyDayError> {
    let document = LedgerJson::from(snapshot);
    encode_binary_snapshot(
        BinarySnapshotKind::IndustryDisruptionLedger,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        CompanyDayError::new(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("industry disruption ledger binary encoding failed: {failure}"),
        )
    })
}

/// 严格解码版本化二进制停产基线账本并重算观察集合与账本哈希。
pub fn decode_industry_disruption_ledger_binary(
    source: &[u8],
) -> Result<IndustryDisruptionLedgerSnapshotV1, CompanyDayError> {
    let document: LedgerJson = decode_binary_snapshot(
        BinarySnapshotKind::IndustryDisruptionLedger,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        CompanyDayError::new(
            CompanyDayErrorCodeV1::SnapshotCorrupt,
            format!("industry disruption ledger binary decoding failed: {failure}"),
        )
    })?;
    decode_document(document)
}

pub(crate) fn decode_industry_disruption_ledger_value(
    value: Value,
) -> Result<IndustryDisruptionLedgerSnapshotV1, CompanyDayError> {
    let document: LedgerJson = serde_json::from_value(value).map_err(|failure| {
        CompanyDayError::new(
            CompanyDayErrorCodeV1::SnapshotCorrupt,
            format!("industry disruption ledger decoding failed: {failure}"),
        )
    })?;
    decode_document(document)
}

fn decode_document(
    document: LedgerJson,
) -> Result<IndustryDisruptionLedgerSnapshotV1, CompanyDayError> {
    if document.last_game_day == EMPTY_INDUSTRY_DISRUPTION_GAME_DAY_V1 {
        if !document.observation_hash.is_empty() || !document.facilities.is_empty() {
            return Err(corrupted(
                "empty industry disruption ledger must not contain observations",
            ));
        }
        let snapshot = IndustryDisruptionLedgerSnapshotV1::empty()?;
        if snapshot.state_hash != document.state_hash {
            return Err(corrupted("industry disruption ledger hash mismatch"));
        }
        return Ok(snapshot);
    }
    let mut previous: Option<&str> = None;
    for facility in &document.facilities {
        if let Some(value) = previous {
            if value >= facility.facility_id.as_str() {
                return Err(corrupted(
                    "industry disruption facilities are not strictly sorted",
                ));
            }
        }
        previous = Some(&facility.facility_id);
    }
    let facilities = document
        .facilities
        .into_iter()
        .map(|value| {
            IndustryDisruptionFacilityEvidenceV1::new(
                value.facility_id,
                value.monthly_income_minor_units,
                value.remaining_disrupted_days_milli,
                value.permanent_damage_minor_units,
                value.restart_cost_minor_units,
                value.functional,
                value.disrupted,
            )
        })
        .collect::<Result<Vec<_>, _>>()
        .map_err(|failure| corrupted(failure.message()))?;
    let snapshot = IndustryDisruptionLedgerSnapshotV1::new(document.last_game_day, facilities)?;
    if snapshot.observation_hash != document.observation_hash
        || snapshot.state_hash != document.state_hash
    {
        return Err(corrupted("industry disruption ledger hash mismatch"));
    }
    Ok(snapshot)
}

fn observation_set_hash(
    last_game_day: i64,
    facilities: &[IndustryDisruptionFacilityEvidenceV1],
) -> Result<String, CompanyDayError> {
    let mut writer = writer(OBSERVATION_SET_HASH_DOMAIN_V1)?;
    text(&mut writer, &last_game_day.to_string())?;
    text(&mut writer, &facilities.len().to_string())?;
    for facility in facilities {
        text(&mut writer, &facility.evidence_hash()?)?;
    }
    Ok(writer.finish_hex())
}

fn ledger_hash(
    last_game_day: i64,
    observation_hash: &str,
    facilities: &[IndustryDisruptionFacilityEvidenceV1],
) -> Result<String, CompanyDayError> {
    let mut writer = writer(LEDGER_HASH_DOMAIN_V1)?;
    text(&mut writer, &last_game_day.to_string())?;
    text(&mut writer, observation_hash)?;
    text(&mut writer, &facilities.len().to_string())?;
    for facility in facilities {
        text(&mut writer, &facility.evidence_hash()?)?;
    }
    Ok(writer.finish_hex())
}

fn writer(domain: &str) -> Result<CanonicalWriter, CompanyDayError> {
    CanonicalWriter::new(domain).map_err(|failure| {
        CompanyDayError::new(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("industry disruption hash failed: {failure}"),
        )
    })
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), CompanyDayError> {
    writer.text(value).map_err(|failure| {
        CompanyDayError::new(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("industry disruption hash failed: {failure}"),
        )
    })
}

fn optional_long(writer: &mut CanonicalWriter, value: Option<i64>) -> Result<(), CompanyDayError> {
    match value {
        Some(long) => {
            text(writer, "some")?;
            text(writer, &long.to_string())
        }
        None => text(writer, "none"),
    }
}

fn require_identifier(value: String, field: &str) -> Result<String, CompanyDayError> {
    let checked = value.trim().to_owned();
    if checked.is_empty()
        || checked.chars().count() > FACILITY_IDENTIFIER_LIMIT_V1
        || checked.chars().any(char::is_control)
    {
        return Err(invalid_input(format!(
            "{field} must contain 1 to {FACILITY_IDENTIFIER_LIMIT_V1} non-control characters"
        )));
    }
    Ok(checked)
}

fn require_non_negative(value: Option<i64>, field: &str) -> Result<Option<i64>, CompanyDayError> {
    if value.is_some_and(|long| long < 0) {
        return Err(invalid_input(format!("{field} must be non-negative")));
    }
    Ok(value)
}

fn invalid_input(message: impl Into<String>) -> CompanyDayError {
    CompanyDayError::new(CompanyDayErrorCodeV1::InvalidInput, message)
}

fn corrupted(message: impl Into<String>) -> CompanyDayError {
    CompanyDayError::new(CompanyDayErrorCodeV1::SnapshotCorrupt, message)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct FacilityEvidenceJson {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    remaining_disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LedgerJson {
    last_game_day: i64,
    observation_hash: String,
    facilities: Vec<FacilityEvidenceJson>,
    state_hash: String,
}

impl From<&IndustryDisruptionFacilityEvidenceV1> for FacilityEvidenceJson {
    fn from(value: &IndustryDisruptionFacilityEvidenceV1) -> Self {
        Self {
            facility_id: value.facility_id.clone(),
            monthly_income_minor_units: value.monthly_income_minor_units,
            remaining_disrupted_days_milli: value.remaining_disrupted_days_milli,
            permanent_damage_minor_units: value.permanent_damage_minor_units,
            restart_cost_minor_units: value.restart_cost_minor_units,
            functional: value.functional,
            disrupted: value.disrupted,
        }
    }
}

impl From<&IndustryDisruptionLedgerSnapshotV1> for LedgerJson {
    fn from(value: &IndustryDisruptionLedgerSnapshotV1) -> Self {
        Self {
            last_game_day: value.last_game_day,
            observation_hash: value.observation_hash.clone(),
            facilities: value
                .facilities
                .iter()
                .map(FacilityEvidenceJson::from)
                .collect(),
            state_hash: value.state_hash.clone(),
        }
    }
}
