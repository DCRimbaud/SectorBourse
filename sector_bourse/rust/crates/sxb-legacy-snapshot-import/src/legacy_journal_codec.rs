//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_journal_codec.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   只读重建旧 JOURNAL v3/v4/v5 的新闻档案、停产基线、开局配置及其与基础日志的规范组合。
//!
//! 边界与不变量：
//!   复用既有 opening/wallet 强类型 decoder，并对新增子载荷逐层核对固定字段顺序、枚举顺序和规范编码。
//!
//! 已知风险：
//!   本模块只读；任何无法由现有 Java 语义闭合的字段顺序或枚举均拒绝为损坏，不补空集合。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use crate::json::{parse_object, JsonObject, JsonValue};
use crate::legacy_json::{required_array, required_bool, required_i64, required_string};
use std::cmp::Ordering;
use sxb_application::{
    decode_opening_journal, decode_wallet_journal, encode_opening_journal, encode_wallet_journal,
    CompanyCatalogBindingV1,
};

const ARCHIVE_KEYS: &[&str] = &["entries", "state_hash"];
const ARCHIVE_ENTRY_KEYS: &[&str] = &[
    "company_id",
    "market_id",
    "game_day",
    "tick",
    "kind",
    "source_id",
    "source_hash",
    "signal_kind",
    "effective_pressure_delta_bps",
    "lifecycle_reason",
];
const LEDGER_KEYS: &[&str] = &[
    "last_game_day",
    "observation_hash",
    "facilities",
    "state_hash",
];
const FACILITY_KEYS: &[&str] = &[
    "facility_id",
    "monthly_income_minor_units",
    "remaining_disrupted_days_milli",
    "permanent_damage_minor_units",
    "restart_cost_minor_units",
    "functional",
    "disrupted",
];
const CAMPAIGN_KEYS: &[&str] = &[
    "schema_version",
    "ticks_per_day",
    "board_lot_size",
    "bootstrap_shares_outstanding_units",
    "bootstrap_fallback_price_raw",
    "multi_instrument_enabled",
    "maximum_instrument_count",
    "company_projection_policy_version",
    "eligible_roles",
    "eligible_kinds",
    "allow_player_owned",
    "allow_non_functional",
    "allow_building",
    "allow_upgrading",
    "company_projection_policy_hash",
    "valuation_policy_version",
    "minimum_market_cap_credits",
    "maximum_market_cap_credits",
    "valuation_policy_hash",
    "configuration_hash",
];
const COMPANY_NEWS_KINDS: &[&str] = &["PUBLIC_SIGNAL", "LIFECYCLE_EVENT"];
const SIGNAL_KINDS: &[&str] = &[
    "MARKET_STRESS",
    "MARKET_RECOVERY",
    "INDUSTRY_DISRUPTION",
    "INDUSTRY_ONLINE",
    "INDUSTRY_UPGRADED",
    "INDUSTRY_OFFLINE",
    "COMMODITY_DEFICIT",
    "COMMODITY_EXCESS",
    "CAMPAIGN_EVENT",
    "FACTION_HOSTILITY",
    "COLONY_ESTABLISHED",
    "COLONY_LOST",
    "MARKET_UPGRADED",
    "MARKET_DOWNGRADED",
    "STATION_ADDED",
    "STATION_REMOVED",
    "GATEWAY_OPENED",
    "TERRAFORMING_COMPLETED",
];
const LIFECYCLE_REASONS: &[&str] = &[
    "COMPANY_REGISTERED",
    "COMPANY_LISTED",
    "OBSERVATION_UPDATED",
    "QUALITY_DEGRADED",
    "HISTORY_ADVANCED",
    "OWNERSHIP_REVIEW_STARTED",
    "OWNERSHIP_REVIEW_RESOLVED",
    "MARKET_MISSING_CANDIDATE",
    "MARKET_TOMBSTONE_CONFIRMED",
    "MARKET_REBIRTH_CANDIDATE",
    "MARKET_REBIRTH_CONFIRMED",
    "MARKET_REPLACED",
    "ENVIRONMENT_RESET",
    "INSTRUMENT_SUSPENDED",
    "DELIST_REVIEW_STARTED",
    "INSTRUMENT_SETTLED",
    "POLICY_CHANGED",
    "SETTLED_MARKET_IGNORED",
    "IDEMPOTENCY_CONFLICT",
    "INVALID_OBSERVATION",
];
const SECTOR_ROLES: &[&str] = &[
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
const INDUSTRY_KINDS: &[&str] = &["INDUSTRY", "STRUCTURE", "OTHER", "UNKNOWN"];

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct JournalArchiveSummary {
    pub(crate) entry_count: usize,
    pub(crate) state_hash: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct JournalDisruptionSummary {
    pub(crate) last_game_day: i64,
    pub(crate) facility_count: usize,
    pub(crate) observation_hash: String,
    pub(crate) state_hash: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct JournalCampaignStartSummary {
    pub(crate) ticks_per_day: i64,
    pub(crate) board_lot_size: i64,
    pub(crate) maximum_instrument_count: i64,
    pub(crate) eligible_role_count: usize,
    pub(crate) eligible_kind_count: usize,
    pub(crate) configuration_hash: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct DecodedJournal {
    pub(crate) version: u32,
    pub(crate) opening_basis_id: String,
    pub(crate) opening_snapshot_hash: String,
    pub(crate) opening_intent_count: usize,
    pub(crate) wallet_intent_count: usize,
    pub(crate) wallet_snapshot_hash: Option<String>,
    pub(crate) binding_count: usize,
    pub(crate) journal_snapshot_hash: String,
    pub(crate) archive: Option<JournalArchiveSummary>,
    pub(crate) disruption: Option<JournalDisruptionSummary>,
    pub(crate) campaign_start: Option<JournalCampaignStartSummary>,
    pub(crate) normalized_output: String,
}

pub(crate) fn decode_journal_v3_plus(source: &str, version: u32) -> Result<DecodedJournal, String> {
    let root =
        parse_object(source).map_err(|error| format!("JOURNAL JSON decoding failed: {error}"))?;
    let schema = required_string(&root, "schema")?;
    if schema != format!("sector_bourse.journal.v{version}") {
        return Err("JOURNAL schema string mismatch".to_owned());
    }
    let opening_value = root
        .get("opening_balance")
        .ok_or_else(|| "JOURNAL opening_balance is missing".to_owned())?;
    let opening_source = opening_value.to_json_text();
    let opening = decode_opening_journal(&opening_source)
        .map_err(|error| format!("opening journal decoding failed: {error}"))?;
    let opening_canonical = encode_opening_journal(&opening)
        .map_err(|error| format!("opening journal encoding failed: {error}"))?;
    let opening_object = parse_object(&opening_canonical)
        .map_err(|error| format!("canonical opening journal JSON failed: {error}"))?;

    let wallet = match root.get("wallet_journal") {
        Some(value) => {
            let text = value.to_json_text();
            let decoded = decode_wallet_journal(&text)
                .map_err(|error| format!("wallet journal decoding failed: {error}"))?;
            let canonical = encode_wallet_journal(&decoded)
                .map_err(|error| format!("wallet journal encoding failed: {error}"))?;
            let object = parse_object(&canonical)
                .map_err(|error| format!("canonical wallet journal JSON failed: {error}"))?;
            Some((decoded, object))
        }
        None => None,
    };

    let bindings = match root.get("company_catalog_bindings") {
        Some(value) => {
            let entries = value
                .as_array()
                .ok_or_else(|| "company_catalog_bindings must be an array".to_owned())?;
            let mut decoded = Vec::with_capacity(entries.len());
            for entry in entries {
                let object = entry
                    .as_object()
                    .ok_or_else(|| "company catalog binding must be an object".to_owned())?;
                crate::legacy_json::exact_keys(
                    object,
                    &["legacy_company_id", "portable_company_id"],
                )?;
                decoded.push(
                    CompanyCatalogBindingV1::new(
                        required_string(object, "legacy_company_id")?,
                        required_string(object, "portable_company_id")?,
                    )
                    .map_err(|error| format!("company catalog binding is invalid: {error}"))?,
                );
            }
            Some(decoded)
        }
        None => None,
    };
    let bindings_value = bindings.as_ref().map(|values| bindings_json(values));

    let archive = match root.get("company_news_archive") {
        Some(value) => Some(decode_archive(value)?),
        None => None,
    };
    let disruption = match root.get("industry_disruption_ledger") {
        Some(value) => Some(decode_disruption_ledger(value)?),
        None => None,
    };
    let campaign_start = match root.get("campaign_start_configuration") {
        Some(value) => Some(decode_campaign_configuration(value)?),
        None => None,
    };

    let has_wallet = wallet
        .as_ref()
        .is_some_and(|(journal, _)| !journal.intents().is_empty());
    let has_bindings = bindings.as_ref().is_some_and(|values| !values.is_empty());
    let has_archive = archive
        .as_ref()
        .is_some_and(|summary| summary.entry_count != 0);
    let has_ledger = disruption.is_some();
    let has_campaign = campaign_start.is_some();
    let expected_schema = if has_campaign {
        5
    } else if has_ledger {
        4
    } else if has_archive {
        3
    } else if has_bindings {
        2
    } else {
        1
    };
    if version != expected_schema {
        return Err(format!(
            "JOURNAL v{version} fields encode as schema v{expected_schema}"
        ));
    }
    if version == 3 && !has_archive {
        return Err("JOURNAL v3 requires a non-empty company_news_archive".to_owned());
    }
    if version == 4 && (archive.is_none() || !has_ledger) {
        return Err("JOURNAL v4 requires archive and disruption ledger".to_owned());
    }
    if version == 5 && !has_campaign {
        return Err("JOURNAL v5 requires campaign_start_configuration".to_owned());
    }

    let mut members = vec![
        ("schema".to_owned(), JsonValue::String(schema.to_owned())),
        (
            "opening_balance".to_owned(),
            JsonValue::Object(opening_object),
        ),
    ];
    if has_wallet {
        let Some((_, wallet_object)) = wallet.as_ref() else {
            return Err("wallet journal disappeared during reconstruction".to_owned());
        };
        members.push((
            "wallet_journal".to_owned(),
            JsonValue::Object(wallet_object.clone()),
        ));
    }
    if has_bindings {
        let Some(bindings) = bindings_value else {
            return Err("company catalog bindings disappeared".to_owned());
        };
        members.push(("company_catalog_bindings".to_owned(), bindings));
    }
    if has_archive || has_ledger {
        let archive_value = root
            .get("company_news_archive")
            .cloned()
            .ok_or_else(|| "JOURNAL archive is missing".to_owned())?;
        members.push(("company_news_archive".to_owned(), archive_value));
    }
    if has_ledger {
        let ledger_value = root
            .get("industry_disruption_ledger")
            .cloned()
            .ok_or_else(|| "JOURNAL disruption ledger is missing".to_owned())?;
        members.push(("industry_disruption_ledger".to_owned(), ledger_value));
    }
    if has_campaign {
        let campaign_value = root
            .get("campaign_start_configuration")
            .cloned()
            .ok_or_else(|| "JOURNAL campaign start configuration is missing".to_owned())?;
        members.push(("campaign_start_configuration".to_owned(), campaign_value));
    }
    members.push((
        "snapshot_hash".to_owned(),
        JsonValue::String(required_string(&root, "snapshot_hash")?.to_owned()),
    ));
    let normalized_output = JsonValue::Object(JsonObject { members }).to_json_text();
    if normalized_output != source {
        return Err("JOURNAL snapshot is not exact canonical JSON".to_owned());
    }

    Ok(DecodedJournal {
        version,
        opening_basis_id: opening.opening_basis_id().to_owned(),
        opening_snapshot_hash: opening.snapshot_hash().to_owned(),
        opening_intent_count: opening.intents().len(),
        wallet_intent_count: wallet
            .as_ref()
            .map_or(0, |(journal, _)| journal.intents().len()),
        wallet_snapshot_hash: wallet
            .as_ref()
            .filter(|(journal, _)| !journal.intents().is_empty())
            .map(|(journal, _)| journal.snapshot_hash().to_owned()),
        binding_count: bindings.as_ref().map_or(0, Vec::len),
        journal_snapshot_hash: required_string(&root, "snapshot_hash")?.to_owned(),
        archive,
        disruption,
        campaign_start,
        normalized_output,
    })
}

fn bindings_json(bindings: &[CompanyCatalogBindingV1]) -> JsonValue {
    JsonValue::Array(
        bindings
            .iter()
            .map(|binding| {
                JsonValue::Object(JsonObject {
                    members: vec![
                        (
                            "legacy_company_id".to_owned(),
                            JsonValue::String(binding.legacy_company_id().to_owned()),
                        ),
                        (
                            "portable_company_id".to_owned(),
                            JsonValue::String(binding.portable_company_id().to_owned()),
                        ),
                    ],
                })
            })
            .collect(),
    )
}

fn decode_archive(value: &JsonValue) -> Result<JournalArchiveSummary, String> {
    let object = value
        .as_object()
        .ok_or_else(|| "company_news_archive must be an object".to_owned())?;
    crate::legacy_json::exact_keys(object, ARCHIVE_KEYS)?;
    let entries = required_array(object, "entries")?;
    let mut previous: Option<ArchiveSortKey> = None;
    let mut previous_identity: Option<String> = None;
    for entry in entries {
        let item = entry
            .as_object()
            .ok_or_else(|| "company news archive entry must be an object".to_owned())?;
        crate::legacy_json::exact_keys(item, ARCHIVE_ENTRY_KEYS)?;
        let company_id = required_string(item, "company_id")?;
        validate_optional_string(item, "market_id")?;
        let game_day = non_negative(required_i64(item, "game_day")?, "archive game_day")?;
        let tick = non_negative(required_i64(item, "tick")?, "archive tick")?;
        let kind = required_string(item, "kind")?;
        if !COMPANY_NEWS_KINDS.contains(&kind) {
            return Err(format!("unknown company news archive kind {kind}"));
        }
        let source_id = required_string(item, "source_id")?;
        let source_hash = required_string(item, "source_hash")?;
        if !crate::encoding::is_raw_sha256(source_hash) {
            return Err("archive source_hash must be 64 lower-case hex".to_owned());
        }
        let _ = validate_optional_enum(item, "signal_kind", SIGNAL_KINDS)?;
        validate_optional_i64(item, "effective_pressure_delta_bps")?;
        let _ = validate_optional_enum(item, "lifecycle_reason", LIFECYCLE_REASONS)?;
        let identity = format!("{company_id}:{kind}:{source_hash}");
        if previous_identity.as_deref() == Some(identity.as_str()) {
            return Err("archive contains duplicate entry identity".to_owned());
        }
        previous_identity = Some(identity);
        let key = ArchiveSortKey {
            company_id: company_id.to_owned(),
            game_day,
            tick,
            kind_ordinal: company_news_kind_ordinal(kind)?,
            source_hash: source_hash.to_owned(),
            source_id: source_id.to_owned(),
        };
        if let Some(previous) = &previous {
            if compare_archive_key(previous, &key) != Ordering::Less {
                return Err("archive entries are not strictly sorted".to_owned());
            }
        }
        previous = Some(key);
    }
    Ok(JournalArchiveSummary {
        entry_count: entries.len(),
        state_hash: required_string(object, "state_hash")?.to_owned(),
    })
}

struct ArchiveSortKey {
    company_id: String,
    game_day: i64,
    tick: i64,
    kind_ordinal: usize,
    source_hash: String,
    source_id: String,
}

fn compare_archive_key(left: &ArchiveSortKey, right: &ArchiveSortKey) -> Ordering {
    left.company_id
        .cmp(&right.company_id)
        .then_with(|| right.game_day.cmp(&left.game_day))
        .then_with(|| right.tick.cmp(&left.tick))
        .then_with(|| left.kind_ordinal.cmp(&right.kind_ordinal))
        .then_with(|| left.source_hash.cmp(&right.source_hash))
        .then_with(|| left.source_id.cmp(&right.source_id))
}

fn company_news_kind_ordinal(value: &str) -> Result<usize, String> {
    COMPANY_NEWS_KINDS
        .iter()
        .position(|candidate| *candidate == value)
        .ok_or_else(|| format!("unknown company news kind {value}"))
}

fn decode_disruption_ledger(value: &JsonValue) -> Result<JournalDisruptionSummary, String> {
    let object = value
        .as_object()
        .ok_or_else(|| "industry_disruption_ledger must be an object".to_owned())?;
    crate::legacy_json::exact_keys(object, LEDGER_KEYS)?;
    let last_game_day = non_negative(required_i64(object, "last_game_day")?, "last_game_day")?;
    let facilities = required_array(object, "facilities")?;
    let mut previous_id: Option<&str> = None;
    for facility in facilities {
        let item = facility
            .as_object()
            .ok_or_else(|| "disruption facility must be an object".to_owned())?;
        crate::legacy_json::exact_keys(item, FACILITY_KEYS)?;
        let facility_id = required_string(item, "facility_id")?;
        if let Some(previous) = previous_id {
            if previous >= facility_id {
                return Err("disruption facilities are not strictly sorted".to_owned());
            }
        }
        previous_id = Some(facility_id);
        validate_optional_i64(item, "monthly_income_minor_units")?;
        validate_optional_i64(item, "remaining_disrupted_days_milli")?;
        validate_optional_i64(item, "permanent_damage_minor_units")?;
        validate_optional_i64(item, "restart_cost_minor_units")?;
        required_bool(item, "functional")?;
        required_bool(item, "disrupted")?;
    }
    Ok(JournalDisruptionSummary {
        last_game_day,
        facility_count: facilities.len(),
        observation_hash: required_string(object, "observation_hash")?.to_owned(),
        state_hash: required_string(object, "state_hash")?.to_owned(),
    })
}

fn decode_campaign_configuration(value: &JsonValue) -> Result<JournalCampaignStartSummary, String> {
    let object = value
        .as_object()
        .ok_or_else(|| "campaign_start_configuration must be an object".to_owned())?;
    crate::legacy_json::exact_keys(object, CAMPAIGN_KEYS)?;
    if required_i64(object, "schema_version")? != 1 {
        return Err("campaign start configuration schema mismatch".to_owned());
    }
    let ticks_per_day = required_i64(object, "ticks_per_day")?;
    let board_lot_size = required_i64(object, "board_lot_size")?;
    let bootstrap_shares = required_i64(object, "bootstrap_shares_outstanding_units")?;
    let fallback_price = required_i64(object, "bootstrap_fallback_price_raw")?;
    let maximum_instrument_count = required_i64(object, "maximum_instrument_count")?;
    if ticks_per_day <= 0
        || board_lot_size <= 0
        || bootstrap_shares <= 0
        || fallback_price <= 0
        || maximum_instrument_count <= 0
        || ticks_per_day > 4_096
        || board_lot_size > 1_000_000
        || bootstrap_shares > 1_000_000_000_000
        || maximum_instrument_count > 256
    {
        return Err("campaign start numeric bounds are invalid".to_owned());
    }
    for key in [
        "multi_instrument_enabled",
        "allow_player_owned",
        "allow_non_functional",
        "allow_building",
        "allow_upgrading",
    ] {
        required_bool(object, key)?;
    }
    let roles = ordered_enum_array(object, "eligible_roles", SECTOR_ROLES)?;
    let kinds = ordered_enum_array(object, "eligible_kinds", INDUSTRY_KINDS)?;
    let company_policy_version = required_string(object, "company_projection_policy_version")?;
    if !is_stable_policy_identifier(company_policy_version) {
        return Err("company projection policy version is invalid".to_owned());
    }
    let valuation_policy_version = required_string(object, "valuation_policy_version")?;
    if !is_visible_short_identifier(valuation_policy_version) {
        return Err("valuation policy version is invalid".to_owned());
    }
    let minimum_cap = required_i64(object, "minimum_market_cap_credits")?;
    let maximum_cap = required_i64(object, "maximum_market_cap_credits")?;
    if minimum_cap <= 0 || maximum_cap < minimum_cap {
        return Err("campaign start market-cap bounds are invalid".to_owned());
    }
    for hash_key in [
        "company_projection_policy_hash",
        "valuation_policy_hash",
        "configuration_hash",
    ] {
        let value = required_string(object, hash_key)?;
        if !crate::encoding::is_raw_sha256(value) {
            return Err(format!("{hash_key} must be 64 lower-case hex"));
        }
    }
    Ok(JournalCampaignStartSummary {
        ticks_per_day,
        board_lot_size,
        maximum_instrument_count,
        eligible_role_count: roles,
        eligible_kind_count: kinds,
        configuration_hash: required_string(object, "configuration_hash")?.to_owned(),
    })
}

fn ordered_enum_array(object: &JsonObject, key: &str, allowed: &[&str]) -> Result<usize, String> {
    let values = required_array(object, key)?;
    if values.is_empty() {
        return Err(format!("{key} must not be empty"));
    }
    let mut previous_ordinal = None;
    for value in values {
        let text = value
            .as_str()
            .ok_or_else(|| format!("{key} entries must be strings"))?;
        let ordinal = allowed
            .iter()
            .position(|candidate| *candidate == text)
            .ok_or_else(|| format!("{key} contains unknown value {text}"))?;
        if let Some(previous) = previous_ordinal {
            if ordinal <= previous {
                return Err(format!("{key} is not in Java enum ordinal order"));
            }
        }
        previous_ordinal = Some(ordinal);
    }
    Ok(values.len())
}

fn validate_optional_string(object: &JsonObject, key: &str) -> Result<(), String> {
    match object.get(key) {
        Some(JsonValue::Null) | Some(JsonValue::String(_)) => Ok(()),
        Some(_) => Err(format!("{key} must be null or a string")),
        None => Err(format!("{key} is missing")),
    }
}

fn validate_optional_enum(
    object: &JsonObject,
    key: &str,
    allowed: &[&str],
) -> Result<Option<String>, String> {
    match object.get(key) {
        Some(JsonValue::Null) => Ok(None),
        Some(JsonValue::String(value)) if allowed.contains(&value.as_str()) => {
            Ok(Some(value.clone()))
        }
        Some(JsonValue::String(value)) => Err(format!("{key} contains unknown enum {value}")),
        Some(_) => Err(format!("{key} must be null or a string")),
        None => Err(format!("{key} is missing")),
    }
}

fn validate_optional_i64(object: &JsonObject, key: &str) -> Result<Option<i64>, String> {
    match object.get(key) {
        Some(JsonValue::Null) => Ok(None),
        Some(JsonValue::Integer(value)) => Ok(Some(*value)),
        Some(_) => Err(format!("{key} must be null or an integer")),
        None => Err(format!("{key} is missing")),
    }
}

fn non_negative(value: i64, label: &str) -> Result<i64, String> {
    if value < 0 {
        Err(format!("{label} must be non-negative"))
    } else {
        Ok(value)
    }
}

fn is_visible_short_identifier(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 96
        && value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
}

fn is_stable_policy_identifier(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 96
        && value.bytes().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'-' | b'_' | b'.' | b':')
        })
}
