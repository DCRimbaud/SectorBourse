//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/src/mapper.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   严格解析 v3 只读状态文本，校验根、公司、头寸、订单、账户、创始人和市场字段，并生成稳定发现项与差异证据。
//!
//! 边界与不变量：
//!   不访问持久化、游戏、终端、ABI 或命令路径；新增分支不得放宽缺失、冲突、范围、重复身份和证据保真约束。
//!
//! 已知风险：
//!   原因码、消息、排序和条件默认值共同构成诊断契约，修改任一规则都必须同步更新冻结向量和回归测试。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use crate::json::{parse_object, Decimal, JsonObject, JsonValue};
use crate::model::{
    LegacyAccountSummary, LegacyCompanySummary, LegacyDifferenceEntry, LegacyFounderPendingOffer,
    LegacyFounderSummary, LegacyImportCategory, LegacyImportFinding, LegacyImportItem,
    LegacyImportPreview, LegacyPositionSummary, LegacyReasonCode, LegacyRootSummary,
    LegacySourceEvidence, LegacyStringMap, LegacyWithheldEntry,
};
use std::collections::{HashMap, HashSet};

const ROOT_FIELDS: &[&str] = &[
    "version",
    "seed",
    "day",
    "moment",
    "started",
    "startTs",
    "startFrac",
    "startCycle",
    "startMonth",
    "startDay",
    "revenueMode",
    "listed",
    "delisted",
    "revEma",
    "profitEma",
    "totalEma",
    "playerEma",
    "revLong",
    "profitLong",
    "sectorRevLong",
    "sectorProfitLong",
    "streaks",
    "owners",
    "codes",
    "news",
    "account",
    "markets",
    "founder",
];

const AVERAGE_ROOT_FIELDS: &[&str] = &[
    "revEma",
    "profitEma",
    "totalEma",
    "playerEma",
    "revLong",
    "profitLong",
    "sectorRevLong",
    "sectorProfitLong",
];

const ACCOUNT_FIELDS: &[&str] = &[
    "cash",
    "loan",
    "debt",
    "realized",
    "dividends",
    "interest",
    "fees",
    "deposited",
    "withdrawn",
    "liquidations",
    "dayStart",
    "flowToday",
    "watch",
    "positions",
    "trades",
    "history",
    "orders",
    "nextOrder",
];

const COMPANY_FIELDS: &[&str] = &[
    "key",
    "sector",
    "faction",
    "code",
    "zh",
    "en",
    "kind",
    "market",
    "listed",
    "shares",
    "price",
    "fair",
    "prev",
    "anchor",
    "mood",
    "push",
    "jitter",
    "ipo",
    "rev",
    "profit",
    "lastRev",
    "lastProfit",
    "revLong",
    "profitLong",
    "days",
    "qProfit",
    "lastDiv",
    "lastDivDay",
    "shock",
    "news",
    "playerVol",
    "hq",
    "colonies",
    "disrupted",
    "profitHist",
    "today",
    "intraday",
    "daily",
    "weekly",
    "monthly",
    "delisted",
    "reason",
    "float",
    "offerDay",
    "paid",
    "raised",
    "base",
    "report",
    "shell",
    "period",
    "offerBan",
    "withheld",
];

const PUBLIC_COMPANY_FIELDS: &[&str] = &[
    "float", "offerDay", "paid", "raised", "base", "report", "shell", "period", "offerBan",
    "withheld",
];

const POSITION_FIELDS: &[&str] = &["key", "code", "shares", "cost"];
const ORDER_FIELDS: &[&str] = &[
    "id", "day", "key", "code", "type", "side", "trigger", "shares",
];
const TRADE_FIELDS: &[&str] = &[
    "day", "code", "side", "shares", "price", "fee", "cash", "note", "pnl",
];
const MARKET_FIELDS: &[&str] = &[
    "instruments",
    "divisors",
    "regime",
    "regimeSince",
    "label",
    "peak",
    "trough",
    "warsUsual",
    "economy",
];
const NEWS_FIELDS: &[&str] = &["day", "type", "code", "zh", "en"];
const FOUNDER_FIELDS: &[&str] = &["pending", "since", "ban"];
const PENDING_OFFER_FIELDS: &[&str] = &[
    "key", "sector", "reason", "fraction", "total", "float", "fair", "price", "gross", "fee",
    "net", "applied", "list",
];

/// 对调用方提供的原始 v3 状态文本执行只读预检；`None` 表示源键缺失。
#[must_use]
pub fn precheck(raw_java_string: Option<&str>) -> LegacyImportPreview {
    let Some(raw) = raw_java_string else {
        return absent_key_preview();
    };
    let evidence = LegacySourceEvidence::capture(raw);
    let root = match parse_object(raw) {
        Ok(root) => root,
        Err(error) => return syntax_failure_preview(evidence, &error),
    };
    let version = read_supported_version(&root);
    if version != Some(3) {
        return version_failure_preview(evidence, &root, version);
    }
    Mapper::new().map(evidence, &root)
}

fn absent_key_preview() -> LegacyImportPreview {
    LegacyImportPreview::new(
        None,
        None,
        None,
        None,
        Vec::new(),
        Vec::new(),
        None,
        vec![LegacyImportFinding::new(
            LegacyReasonCode::LegacyKeyAbsent,
            "$",
            "The legacy persistence key is absent.",
        )],
        Vec::new(),
        Vec::new(),
        Vec::new(),
    )
}

fn syntax_failure_preview(
    evidence: LegacySourceEvidence,
    error: &crate::json::StrictJsonError,
) -> LegacyImportPreview {
    let code = if error.is_duplicate_key() {
        LegacyReasonCode::JsonDuplicateKey
    } else {
        LegacyReasonCode::JsonSyntaxInvalid
    };
    LegacyImportPreview::new(
        Some(evidence),
        None,
        None,
        None,
        Vec::new(),
        Vec::new(),
        None,
        vec![LegacyImportFinding::new(
            code,
            "$",
            format!("Strict JSON parse failed: {}", error.message()),
        )],
        Vec::new(),
        Vec::new(),
        Vec::new(),
    )
}

fn version_failure_preview(
    evidence: LegacySourceEvidence,
    root: &JsonObject,
    version: Option<i32>,
) -> LegacyImportPreview {
    let finding = if !root.contains_key("version") {
        LegacyImportFinding::new(
            LegacyReasonCode::VersionMissing,
            "$.version",
            "The required top-level version field is absent.",
        )
    } else if version.is_none() {
        LegacyImportFinding::new(
            LegacyReasonCode::FieldTypeInvalid,
            "$.version",
            "The source version must be an exact JSON integer.",
        )
    } else {
        LegacyImportFinding::new(
            LegacyReasonCode::VersionUnsupported,
            "$.version",
            "Only legacy v3 state is supported by this preview.",
        )
    };
    LegacyImportPreview::new(
        Some(evidence),
        version,
        None,
        None,
        Vec::new(),
        Vec::new(),
        None,
        vec![finding],
        Vec::new(),
        Vec::new(),
        Vec::new(),
    )
}

fn read_supported_version(root: &JsonObject) -> Option<i32> {
    root.get("version")
        .and_then(JsonValue::as_decimal)
        .and_then(Decimal::exact_i32)
}

struct IndexedObject<'a> {
    index: usize,
    object: &'a JsonObject,
}

struct Mapper {
    blockers: Vec<LegacyImportFinding>,
    warnings: Vec<LegacyImportFinding>,
    items: Vec<LegacyImportItem>,
    differences: Vec<LegacyDifferenceEntry>,
    account: Option<LegacyAccountSummary>,
    root_summary: Option<LegacyRootSummary>,
    founder: Option<LegacyFounderSummary>,
    positions: HashMap<String, LegacyPositionSummary>,
    companies: HashMap<String, LegacyCompanySummary>,
    known_company_keys: HashSet<String>,
    company_codes: HashMap<String, String>,
    company_keys_by_code: HashMap<String, String>,
}

impl Mapper {
    fn new() -> Self {
        Self {
            blockers: Vec::new(),
            warnings: Vec::new(),
            items: Vec::new(),
            differences: Vec::new(),
            account: None,
            root_summary: None,
            founder: None,
            positions: HashMap::new(),
            companies: HashMap::new(),
            known_company_keys: HashSet::new(),
            company_codes: HashMap::new(),
            company_keys_by_code: HashMap::new(),
        }
    }

    fn map(mut self, evidence: LegacySourceEvidence, root: &JsonObject) -> LegacyImportPreview {
        self.map_all(root);
        LegacyImportPreview::new(
            Some(evidence),
            Some(3),
            self.root_summary,
            self.account,
            self.positions.into_values().collect(),
            self.companies.into_values().collect(),
            self.founder,
            self.blockers,
            self.warnings,
            self.items,
            self.differences,
        )
    }

    fn map_all(&mut self, root: &JsonObject) {
        self.scan_unknown_fields(root, ROOT_FIELDS, "$");
        self.scan_object_array_unknown_fields(root, "news", "$", NEWS_FIELDS);
        self.root_summary = self.map_root_summary(root);
        let account = object_value(root, "account");
        self.map_companies(root);
        if let Some(account) = account {
            self.map_positions(account);
            let order_count = self.map_orders(account);
            let trade_count = self.count_trades(account);
            let history_count = self.count_history(account);
            self.map_account(account, order_count, trade_count, history_count);
        }
        self.map_founder(root);
        self.map_markets(root);
    }

    fn map_root_summary(&mut self, root: &JsonObject) -> Option<LegacyRootSummary> {
        let seed = self.required_long(root, "seed", "$", true);
        let day = self.required_int(root, "day", "$");
        let moment = self.required_long(root, "moment", "$", true);
        let started = self.required_boolean(root, "started", "$");
        let start_timestamp = self.required_long(root, "startTs", "$", true);
        let start_fraction = self.required_decimal(root, "startFrac", "$");
        let start_cycle = self.required_int(root, "startCycle", "$");
        let start_month = self.required_int(root, "startMonth", "$");
        let start_day = self.required_int(root, "startDay", "$");
        let revenue_mode = self.required_text_allowing_blank(root, "revenueMode", "$");
        let mut average_values = Vec::new();
        for field in AVERAGE_ROOT_FIELDS {
            if let Some(values) = self.required_decimal_map(root, field, "$") {
                average_values.push(((*field).to_owned(), LegacyStringMap::from_entries(values)));
            }
        }
        let streaks = self.required_integer_pair_map(root, "streaks", "$");
        let owners = self.required_string_map(root, "owners", "$");
        let codes = self.required_string_array(root, "codes", "$");
        let listed_count = self.required_array_size(root, "listed", "$");
        let delisted_count = self.required_array_size(root, "delisted", "$");
        let news_count = self.required_array_size(root, "news", "$");
        let account = self.required_object(root, "account", "$", "$.account");
        let markets = self.required_object(root, "markets", "$", "$.markets");
        let founder = self.required_object(root, "founder", "$", "$.founder");
        let (
            Some(seed),
            Some(day),
            Some(moment),
            Some(started),
            Some(start_timestamp),
            Some(start_fraction),
            Some(start_cycle),
            Some(start_month),
            Some(start_day),
            Some(revenue_mode),
            Some(streaks),
            Some(owners),
            Some(codes),
            Some(listed_count),
            Some(delisted_count),
            Some(news_count),
            Some(account),
            Some(markets),
            Some(founder),
        ) = (
            seed,
            day,
            moment,
            started,
            start_timestamp,
            start_fraction,
            start_cycle,
            start_month,
            start_day,
            revenue_mode,
            streaks,
            owners,
            codes,
            listed_count,
            delisted_count,
            news_count,
            account,
            markets,
            founder,
        )
        else {
            return None;
        };
        if average_values.len() != AVERAGE_ROOT_FIELDS.len() {
            return None;
        }
        let _ = (account, markets, founder);
        match LegacyRootSummary::new(
            3,
            seed,
            day,
            moment,
            started,
            start_timestamp,
            start_fraction.canonical().to_owned(),
            start_cycle,
            start_month,
            start_day,
            revenue_mode,
            average_values,
            streaks,
            owners,
            codes,
            listed_count,
            delisted_count,
            news_count,
        ) {
            Ok(summary) => Some(summary),
            Err(message) => {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    "$",
                    format!("Root summary is invalid: {message}"),
                );
                None
            }
        }
    }

    fn map_companies(&mut self, root: &JsonObject) {
        let listed = self.required_object_array(root, "listed", "$", "$.listed", true);
        let delisted = self.required_object_array(root, "delisted", "$", "$.delisted", true);
        self.map_company_rows(&listed, "$.listed", false);
        self.map_company_rows(&delisted, "$.delisted", true);
    }

    fn map_company_rows(
        &mut self,
        rows: &[IndexedObject<'_>],
        base_path: &str,
        from_delisted_collection: bool,
    ) {
        for indexed in rows {
            let path = format!("{base_path}[{}]", indexed.index);
            let Some(company) = self.map_company(indexed.object, &path, from_delisted_collection)
            else {
                continue;
            };
            if self.companies.contains_key(company.key()) {
                self.add_blocker(
                    LegacyReasonCode::DuplicateIdentity,
                    format!("{path}.key"),
                    "Company key appears more than once across listed and delisted collections.",
                );
                continue;
            }
            let previous = self
                .company_keys_by_code
                .entry(company.code().to_owned())
                .or_insert_with(|| company.key().to_owned())
                .clone();
            if previous != company.key() {
                self.add_blocker(
                    LegacyReasonCode::DuplicateIdentity,
                    format!("{path}.code"),
                    "Company display code is already used by another company.",
                );
                continue;
            }
            self.company_codes
                .insert(company.key().to_owned(), company.code().to_owned());
            self.add_item(
                LegacyImportCategory::Company,
                company.key().to_owned(),
                path.clone(),
                "companies.legacy_company",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                path.clone(),
                format!(
                    "{}|price={}|shares={}",
                    company.code(),
                    company.price(),
                    company.shares()
                ),
                "companies.legacy_company",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.float"),
                company.float_fraction().to_owned(),
                "companies.legacy_company.public_float_fraction",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.paid"),
                company.paid_total().to_owned(),
                "companies.legacy_company.paid_total",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.raised"),
                company.raised().to_owned(),
                "companies.legacy_company.raised",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.base"),
                company.base_profit().to_owned(),
                "companies.legacy_company.base_profit",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.report"),
                company.report_ratio().to_owned(),
                "companies.legacy_company.report_ratio",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.shell"),
                company.shell_months().to_string(),
                "companies.legacy_company.shell_months",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.period"),
                company.period_start().to_string(),
                "companies.legacy_company.period_start",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            self.add_difference(
                format!("{path}.offerBan"),
                company.offer_ban_until().to_string(),
                "companies.legacy_company.offer_ban_until",
                LegacyReasonCode::LegacyCompanyFromV3,
            );
            if company.withheld().is_empty() {
                self.add_difference(
                    format!("{path}.withheld"),
                    "[]",
                    "companies.legacy_company.withheld_claims",
                    LegacyReasonCode::LegacyCompanyFromV3,
                );
            } else {
                for entry in company.withheld() {
                    self.add_difference(
                        format!("{path}.withheld[{}]", entry.source_index()),
                        format!("day={}|amount={}", entry.day(), entry.amount()),
                        "companies.legacy_company.withheld_claims",
                        LegacyReasonCode::LegacyCompanyFromV3,
                    );
                }
            }
            if company.is_delisted() {
                self.add_difference(
                    format!("{path}.reason"),
                    if company.delist_reason().is_empty() {
                        "(empty)".to_owned()
                    } else {
                        company.delist_reason().to_owned()
                    },
                    "companies.legacy_company.delist_reason",
                    LegacyReasonCode::LegacyCompanyFromV3,
                );
            }
            self.warn_high_risk_company_family(&company, &path);
            self.companies.insert(company.key().to_owned(), company);
        }
    }

    fn map_company(
        &mut self,
        row: &JsonObject,
        path: &str,
        from_delisted_collection: bool,
    ) -> Option<LegacyCompanySummary> {
        self.scan_unknown_fields(row, COMPANY_FIELDS, path);
        let key = self.required_text(row, "key", path, true);
        let code = self.required_text(row, "code", path, true);
        if let Some(value) = &key {
            self.known_company_keys.insert(value.clone());
        }
        let kind_present = row.contains_key("kind");
        let mut kind = self.optional_text(row, "kind", path, false);
        let kind_invalid = kind_present && kind.is_none();
        if kind.is_none() {
            kind = Some("stock".to_owned());
        }
        let sector = self.optional_text(row, "sector", path, true);
        let faction = self.optional_text(row, "faction", path, true);
        let listed_day = self.required_int(row, "listed", path);
        let shares = self.required_long(row, "shares", path, false);
        let price = self.required_non_negative_decimal(row, "price", path);
        let fair = self.required_non_negative_decimal(row, "fair", path);
        let previous_close = self.required_non_negative_decimal(row, "prev", path);
        let ipo_price = self.required_non_negative_decimal(row, "ipo", path);
        let float_present = row.contains_key("float");
        let mixed_public_shape =
            !float_present && has_any_field_except(row, PUBLIC_COMPANY_FIELDS, "float");
        let float_fraction = if float_present {
            let value = self.required_unit_interval(row, "float", path);
            if value
                .as_ref()
                .is_some_and(|fraction| fraction.canonical() == "0")
            {
                self.add_blocker(
                    LegacyReasonCode::FieldConflict,
                    format!("{path}.float"),
                    "An explicit public-float field must be greater than zero.",
                );
                None
            } else {
                value.map(|fraction| fraction.canonical().to_owned())
            }
        } else if mixed_public_shape {
            self.add_blocker(
                LegacyReasonCode::FieldConflict,
                format!("{path}.float"),
                "Public-company fields are present but the public-float field is absent.",
            );
            None
        } else {
            self.add_warning(
                LegacyReasonCode::FieldMissing,
                format!("{path}.float"),
                "v3 omits float for non-public companies; default zero is used.",
            );
            Some("0".to_owned())
        };
        let public_company = float_present || mixed_public_shape;
        let offer_day = if public_company {
            self.required_non_negative_int(row, "offerDay", path, true)
        } else {
            self.add_warning(
                LegacyReasonCode::FieldMissing,
                format!("{path}.offerDay"),
                "v3 omits offerDay for non-public companies; the listed day is used.",
            );
            listed_day
        };
        let paid_total = if public_company {
            self.required_non_negative_decimal(row, "paid", path)
                .map(|value| value.canonical().to_owned())
        } else {
            self.optional_non_negative_decimal_or_default(
                row,
                "paid",
                path,
                "0",
                "v3 omits paid for non-public companies; default zero is used.",
            )
        };
        let raised = if public_company {
            self.required_non_negative_decimal(row, "raised", path)
                .map(|value| value.canonical().to_owned())
        } else {
            self.optional_non_negative_decimal_or_default(
                row,
                "raised",
                path,
                "0",
                "v3 omits raised for non-public companies; default zero is used.",
            )
        };
        let base_profit = if public_company {
            self.required_decimal(row, "base", path)
                .map(|value| value.canonical().to_owned())
        } else {
            self.optional_decimal_or_default(
                row,
                "base",
                path,
                "-1",
                "v3 omits base for non-public companies; default -1 is used.",
            )
        };
        let report_ratio = if public_company {
            self.required_unit_interval(row, "report", path)
                .map(|value| value.canonical().to_owned())
        } else {
            self.optional_unit_interval_or_default(
                row,
                "report",
                path,
                "1",
                "v3 omits report for non-public companies; default 1 is used.",
            )
        };
        let shell_months = if public_company {
            self.required_non_negative_int(row, "shell", path, true)
        } else {
            self.optional_non_negative_int_or_default(
                row,
                "shell",
                path,
                0,
                "v3 omits shell for non-public companies; default zero is used.",
            )
        };
        let period_start = if public_company {
            self.required_bounded_int(row, "period", path, -1)
        } else {
            self.optional_bounded_int_or_default(row, "period", path, -1, -1)
        };
        let offer_ban_until = if public_company {
            self.required_non_negative_int(row, "offerBan", path, true)
        } else {
            self.optional_non_negative_int_or_default(
                row,
                "offerBan",
                path,
                0,
                "v3 omits offerBan for non-public companies; default zero is used.",
            )
        };
        let withheld = self.withheld_entries(row, path, public_company);
        let delisted_marker = self.optional_int(row, "delisted", path);
        let has_delisted_marker = row.contains_key("delisted");
        if has_delisted_marker && delisted_marker.is_none() {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                format!("{path}.delisted"),
                "Delisted day must be an exact JSON integer.",
            );
        }
        let delisted_marker_out_of_range = delisted_marker.is_some_and(|day| day < -1);
        if delisted_marker_out_of_range {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{path}.delisted"),
                "Delisted day cannot be less than -1.",
            );
        }
        let delisted = from_delisted_collection || delisted_marker.is_some();
        if !from_delisted_collection && delisted_marker.is_some() {
            self.add_blocker(
                LegacyReasonCode::FieldConflict,
                path,
                "A listed-company row carries a delisted marker.",
            );
        }
        if from_delisted_collection && delisted_marker.is_none() {
            self.add_warning(
                LegacyReasonCode::FieldUnavailableInV3,
                format!("{path}.delisted"),
                "The delisted collection entry has no persisted delist day.",
            );
        }
        let delist_reason = self.optional_text(row, "reason", path, false);
        if delisted && !row.contains_key("reason") {
            self.add_warning(
                LegacyReasonCode::FieldMissing,
                format!("{path}.reason"),
                "v3 delisted company has no reason; default empty text is used.",
            );
        } else if !delisted && row.contains_key("reason") {
            self.add_warning(
                LegacyReasonCode::FieldConflict,
                format!("{path}.reason"),
                "A listed-company row carries a delist reason; the text is retained as evidence.",
            );
        }
        if key.is_none()
            || code.is_none()
            || kind_invalid
            || listed_day.is_none()
            || shares.is_none()
            || price.is_none()
            || fair.is_none()
            || previous_close.is_none()
            || ipo_price.is_none()
            || float_fraction.is_none()
            || offer_day.is_none()
            || paid_total.is_none()
            || raised.is_none()
            || base_profit.is_none()
            || report_ratio.is_none()
            || shell_months.is_none()
            || period_start.is_none()
            || offer_ban_until.is_none()
            || (has_delisted_marker && delisted_marker.is_none())
            || delisted_marker_out_of_range
        {
            return None;
        }
        let (
            Some(key),
            Some(code),
            Some(kind),
            Some(listed_day),
            Some(shares),
            Some(price),
            Some(fair),
            Some(previous_close),
            Some(ipo_price),
            Some(float_fraction),
            Some(paid_total),
            Some(raised),
            Some(base_profit),
            Some(report_ratio),
            Some(shell_months),
            Some(period_start),
            Some(offer_ban_until),
        ) = (
            key,
            code,
            kind,
            listed_day,
            shares,
            price,
            fair,
            previous_close,
            ipo_price,
            float_fraction,
            paid_total,
            raised,
            base_profit,
            report_ratio,
            shell_months,
            period_start,
            offer_ban_until,
        )
        else {
            return None;
        };
        match LegacyCompanySummary::new(
            key,
            code,
            Some(kind),
            sector,
            faction,
            listed_day,
            shares,
            price.canonical().to_owned(),
            fair.canonical().to_owned(),
            previous_close.canonical().to_owned(),
            ipo_price.canonical().to_owned(),
            float_fraction,
            paid_total,
            raised,
            base_profit,
            report_ratio,
            shell_months,
            period_start,
            offer_ban_until,
            withheld,
            delisted,
            delisted_marker.unwrap_or(-1),
            delist_reason,
        ) {
            Ok(company) => Some(company),
            Err(message) => {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    path,
                    format!("Company summary is invalid: {message}"),
                );
                None
            }
        }
    }

    fn warn_high_risk_company_family(&mut self, company: &LegacyCompanySummary, path: &str) {
        match company.kind() {
            "future" => self.add_warning(
                LegacyReasonCode::FutureContractRequiresConfirmation,
                format!("{path}.kind"),
                "The legacy price-only future is not converted into a dated contract.",
            ),
            "fund" => self.add_warning(
                LegacyReasonCode::FundProductRequiresConfirmation,
                format!("{path}.kind"),
                "The legacy fund needs an explicit future product-family mapping.",
            ),
            "stock" | "index" => {}
            _ => self.add_warning(
                LegacyReasonCode::UnknownInstrumentKind,
                format!("{path}.kind"),
                "Unknown legacy instrument kind is preserved for explicit review.",
            ),
        }
    }

    fn map_positions(&mut self, account: &JsonObject) {
        let rows = self.required_object_array(
            account,
            "positions",
            "$.account",
            "$.account.positions",
            true,
        );
        for indexed in rows {
            let row = indexed.object;
            let path = format!("$.account.positions[{}]", indexed.index);
            self.scan_unknown_fields(row, POSITION_FIELDS, &path);
            let key = self.required_text(row, "key", &path, true);
            let code = self.required_text(row, "code", &path, true);
            let shares = self.required_long(row, "shares", &path, true);
            let cost = self.required_non_negative_decimal(row, "cost", &path);
            let (Some(key), Some(code), Some(shares), Some(cost)) = (key, code, shares, cost)
            else {
                continue;
            };
            if shares == 0 {
                self.add_warning(
                    LegacyReasonCode::FieldRangeInvalid,
                    format!("{path}.shares"),
                    "Zero-share legacy position is not an open position and is omitted.",
                );
                continue;
            }
            let position = match LegacyPositionSummary::new(
                key.clone(),
                code.clone(),
                shares,
                cost.canonical().to_owned(),
            ) {
                Ok(position) => position,
                Err(message) => {
                    self.add_blocker(
                        LegacyReasonCode::FieldRangeInvalid,
                        &path,
                        format!("Position summary is invalid: {message}"),
                    );
                    continue;
                }
            };
            if !self.known_company_keys.contains(&key) {
                self.add_blocker(
                    LegacyReasonCode::PositionReferenceUnresolved,
                    format!("{path}.key"),
                    "Position references no company key in the same v3 source.",
                );
            }
            if let Some(company_code) = self.company_codes.get(&key) {
                if company_code != &code {
                    self.add_blocker(
                        LegacyReasonCode::FieldConflict,
                        format!("{path}.code"),
                        "Position code conflicts with the referenced company code.",
                    );
                }
            }
            if self.positions.insert(key.clone(), position).is_some() {
                self.add_blocker(
                    LegacyReasonCode::DuplicateIdentity,
                    format!("{path}.key"),
                    "Position key appears more than once.",
                );
                continue;
            }
            self.add_item(
                LegacyImportCategory::Position,
                key.clone(),
                path.clone(),
                "accounts.legacy_position",
                LegacyReasonCode::LegacyPositionFromV3,
            );
            self.add_difference(
                path,
                format!("{}|shares={}|cost={}", code, shares, cost.canonical()),
                "accounts.legacy_position",
                LegacyReasonCode::LegacyPositionFromV3,
            );
        }
    }

    fn map_orders(&mut self, account: &JsonObject) -> usize {
        let rows =
            self.required_object_array(account, "orders", "$.account", "$.account.orders", true);
        let mut identities = HashSet::new();
        let mut valid_count: usize = 0;
        for indexed in rows {
            let row = indexed.object;
            let path = format!("$.account.orders[{}]", indexed.index);
            self.scan_unknown_fields(row, ORDER_FIELDS, &path);
            let id = self.required_non_negative_int(row, "id", &path, false);
            let day = self.required_int(row, "day", &path);
            let key = self.required_text(row, "key", &path, true);
            let code = self.required_text(row, "code", &path, true);
            let order_type = self.required_text(row, "type", &path, true);
            let side = self.required_text(row, "side", &path, true);
            let trigger = self.required_non_negative_decimal(row, "trigger", &path);
            let shares = self.required_long(row, "shares", &path, false);
            let (
                Some(id),
                Some(day),
                Some(key),
                Some(code),
                Some(order_type),
                Some(side),
                Some(trigger),
                Some(shares),
            ) = (id, day, key, code, order_type, side, trigger, shares)
            else {
                continue;
            };
            let _ = day;
            if shares <= 0 {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    format!("{path}.shares"),
                    "Conditional-order shares must be positive.",
                );
                continue;
            }
            if !identities.insert(id) {
                self.add_blocker(
                    LegacyReasonCode::DuplicateIdentity,
                    format!("{path}.id"),
                    "Conditional-order ID appears more than once.",
                );
                continue;
            }
            if !self.known_company_keys.contains(&key) {
                self.add_blocker(
                    LegacyReasonCode::PositionReferenceUnresolved,
                    format!("{path}.key"),
                    "Conditional order references no company key in the same v3 source.",
                );
            }
            if let Some(company_code) = self.company_codes.get(&key) {
                if company_code != &code {
                    self.add_blocker(
                        LegacyReasonCode::FieldConflict,
                        format!("{path}.code"),
                        "Conditional-order code conflicts with the referenced company code.",
                    );
                }
            }
            if !matches!(order_type.as_str(), "limit" | "stop" | "take") {
                self.add_warning(
                    LegacyReasonCode::FieldUnrecognized,
                    format!("{path}.type"),
                    "Unknown legacy conditional-order type requires explicit confirmation.",
                );
            }
            if !matches!(side.as_str(), "buy" | "sell" | "short" | "cover") {
                self.add_warning(
                    LegacyReasonCode::FieldUnrecognized,
                    format!("{path}.side"),
                    "Unknown legacy conditional-order side requires explicit confirmation.",
                );
            }
            self.add_warning(
                LegacyReasonCode::ConditionalOrderRequiresConfirmation,
                path.clone(),
                "Legacy conditional orders require per-order confirmation before migration.",
            );
            self.add_item(
                LegacyImportCategory::Order,
                id.to_string(),
                path.clone(),
                "orders.LEGACY_CONDITIONAL",
                LegacyReasonCode::ConditionalOrderRequiresConfirmation,
            );
            self.add_difference(
                path,
                format!("{code}|{order_type}|{side}|trigger={}", trigger.canonical()),
                "orders.LEGACY_CONDITIONAL",
                LegacyReasonCode::ConditionalOrderRequiresConfirmation,
            );
            valid_count = valid_count.saturating_add(1);
        }
        valid_count
    }

    fn count_trades(&mut self, account: &JsonObject) -> usize {
        let rows = self.optional_array(account, "trades", "$.account", false);
        for (row_index, value) in rows.iter().enumerate() {
            let path = format!("$.account.trades[{row_index}]");
            if let Some(trade) = value.as_object() {
                self.scan_unknown_fields(trade, TRADE_FIELDS, &path);
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    path,
                    "Each legacy trade row must be a JSON object.",
                );
            }
        }
        if !rows.is_empty() {
            self.add_warning(
                LegacyReasonCode::TradesNotMigratable,
                "$.account.trades",
                "Legacy trade rows are retained as evidence and are not financial truth.",
            );
            self.add_item(
                LegacyImportCategory::Trades,
                "account.trades",
                "$.account.trades",
                "history.retained_evidence_only",
                LegacyReasonCode::TradesNotMigratable,
            );
        }
        rows.len()
    }

    fn count_history(&mut self, account: &JsonObject) -> usize {
        let rows = self.optional_array(account, "history", "$.account", false);
        for (row_index, value) in rows.iter().enumerate() {
            let path = format!("$.account.history[{row_index}]");
            let Some(pair) = value.as_array() else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    path,
                    "Each legacy account-curve row must be a JSON array.",
                );
                continue;
            };
            let valid = pair.len() == 2
                && pair[0].as_decimal().and_then(Decimal::exact_i32).is_some()
                && pair[1].as_decimal().is_some();
            if !valid {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    path,
                    "Legacy account-curve rows must contain exactly [integerDay, decimalEquity].",
                );
            }
        }
        if !rows.is_empty() {
            self.add_warning(
                LegacyReasonCode::HistoryNotMigratable,
                "$.account.history",
                "Legacy account history is retained as evidence only.",
            );
            self.add_item(
                LegacyImportCategory::History,
                "account.history",
                "$.account.history",
                "history.retained_evidence_only",
                LegacyReasonCode::HistoryNotMigratable,
            );
        }
        rows.len()
    }

    fn map_account(
        &mut self,
        account: &JsonObject,
        order_count: usize,
        trade_count: usize,
        history_count: usize,
    ) {
        self.scan_unknown_fields(account, ACCOUNT_FIELDS, "$.account");
        let cash = self.required_non_negative_decimal(account, "cash", "$.account");
        let loan = self.required_non_negative_decimal(account, "loan", "$.account");
        let debt = self.required_non_negative_decimal(account, "debt", "$.account");
        let realized = self.required_decimal(account, "realized", "$.account");
        let dividends = self.required_non_negative_decimal(account, "dividends", "$.account");
        let interest = self.required_non_negative_decimal(account, "interest", "$.account");
        let fees = self.required_non_negative_decimal(account, "fees", "$.account");
        let deposited = self.required_non_negative_decimal(account, "deposited", "$.account");
        let withdrawn = self.required_non_negative_decimal(account, "withdrawn", "$.account");
        let day_start = self.required_decimal(account, "dayStart", "$.account");
        let flow_today = self.required_decimal(account, "flowToday", "$.account");
        let liquidations =
            self.required_non_negative_int(account, "liquidations", "$.account", true);
        let next_order = self.required_non_negative_int(account, "nextOrder", "$.account", false);
        let watch = self.optional_string_array(account, "watch", "$.account");
        let (
            Some(cash),
            Some(loan),
            Some(debt),
            Some(realized),
            Some(dividends),
            Some(interest),
            Some(fees),
            Some(deposited),
            Some(withdrawn),
            Some(day_start),
            Some(flow_today),
            Some(liquidations),
            Some(next_order),
        ) = (
            cash,
            loan,
            debt,
            realized,
            dividends,
            interest,
            fees,
            deposited,
            withdrawn,
            day_start,
            flow_today,
            liquidations,
            next_order,
        )
        else {
            return;
        };
        let cash_text = cash.canonical().to_owned();
        let loan_text = loan.canonical().to_owned();
        let debt_text = debt.canonical().to_owned();
        let realized_text = realized.canonical().to_owned();
        let dividends_text = dividends.canonical().to_owned();
        let interest_text = interest.canonical().to_owned();
        let fees_text = fees.canonical().to_owned();
        let deposited_text = deposited.canonical().to_owned();
        let withdrawn_text = withdrawn.canonical().to_owned();
        let day_start_text = day_start.canonical().to_owned();
        let flow_today_text = flow_today.canonical().to_owned();
        match LegacyAccountSummary::new(
            cash_text.clone(),
            loan_text.clone(),
            debt_text.clone(),
            realized_text.clone(),
            dividends_text.clone(),
            interest_text.clone(),
            fees_text.clone(),
            deposited_text.clone(),
            withdrawn_text.clone(),
            day_start_text.clone(),
            flow_today_text.clone(),
            liquidations,
            next_order,
            self.positions.len(),
            order_count,
            trade_count,
            history_count,
            watch,
        ) {
            Ok(summary) => self.account = Some(summary),
            Err(message) => {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    "$.account",
                    format!("Account summary is invalid: {message}"),
                );
                return;
            }
        }
        self.add_account_differences(
            "$.account.cash",
            &cash_text,
            "accounts.opening_balance.cash_free",
        );
        self.add_account_differences(
            "$.account.loan",
            &loan_text,
            "accounts.opening_balance.loan",
        );
        self.add_account_differences(
            "$.account.debt",
            &debt_text,
            "accounts.opening_balance.debt",
        );
        self.add_account_differences(
            "$.account.realized",
            &realized_text,
            "accounts.projection.realized",
        );
        self.add_account_differences(
            "$.account.dividends",
            &dividends_text,
            "accounts.projection.dividends",
        );
        self.add_account_differences(
            "$.account.interest",
            &interest_text,
            "accounts.projection.interest",
        );
        self.add_account_differences("$.account.fees", &fees_text, "accounts.projection.fees");
        self.add_account_differences(
            "$.account.deposited",
            &deposited_text,
            "accounts.projection.deposited",
        );
        self.add_account_differences(
            "$.account.withdrawn",
            &withdrawn_text,
            "accounts.projection.withdrawn",
        );
        self.add_account_differences(
            "$.account.dayStart",
            &day_start_text,
            "accounts.projection.day_start_equity",
        );
        self.add_account_differences(
            "$.account.flowToday",
            &flow_today_text,
            "accounts.projection.flow_today",
        );
        self.add_item(
            LegacyImportCategory::Account,
            "account",
            "$.account",
            "accounts.opening_balance",
            LegacyReasonCode::OpeningBalanceFromV3,
        );
    }

    fn map_founder(&mut self, root: &JsonObject) {
        if let Some(founder) = object_value(root, "founder") {
            self.scan_unknown_fields(founder, FOUNDER_FIELDS, "$.founder");
            let pending = self.map_pending_offers(founder);
            let since = self.map_day_map(founder, "since", "$.founder");
            let ban = self.map_day_map(founder, "ban", "$.founder");
            let has_state = !pending.is_empty() || !since.is_empty() || !ban.is_empty();
            match LegacyFounderSummary::new(pending, since, ban) {
                Ok(summary) => self.founder = Some(summary),
                Err(message) => self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    "$.founder",
                    format!("Founder summary is invalid: {message}"),
                ),
            }
            if has_state {
                self.add_warning(
                    LegacyReasonCode::FounderStateRequiresConfirmation,
                    "$.founder",
                    "Founder offer or ban state requires explicit user confirmation.",
                );
            }
            self.add_item(
                LegacyImportCategory::Founder,
                "player",
                "$.founder",
                "REQUIRES_CONFIRMATION",
                LegacyReasonCode::FounderStateRequiresConfirmation,
            );
        }
        self.add_warning(
            LegacyReasonCode::FieldUnavailableInV3,
            "$.founder.lastPayment",
            "Founder.lastPayment is not serialized by v3 and cannot be reconstructed.",
        );
    }

    fn map_pending_offers(&mut self, founder: &JsonObject) -> Vec<LegacyFounderPendingOffer> {
        let rows =
            self.required_object_array(founder, "pending", "$.founder", "$.founder.pending", false);
        let mut offers = Vec::new();
        let mut identities = HashSet::new();
        for indexed in rows {
            let row = indexed.object;
            let path = format!("$.founder.pending[{}]", indexed.index);
            self.scan_unknown_fields(row, PENDING_OFFER_FIELDS, &path);
            let Some(offer) = self.map_pending_offer(row, &path) else {
                continue;
            };
            if !identities.insert(offer.key().to_owned()) {
                self.add_blocker(
                    LegacyReasonCode::DuplicateIdentity,
                    format!("{path}.key"),
                    "Founder pending-offer key appears more than once.",
                );
                continue;
            }
            self.add_item(
                LegacyImportCategory::Founder,
                format!("pending/{}", offer.key()),
                path.clone(),
                "corporate.founder.pending_offer",
                LegacyReasonCode::FounderStateRequiresConfirmation,
            );
            self.add_difference(
                path,
                format!(
                    "{}|gross={}|net={}",
                    offer.key(),
                    offer.gross(),
                    offer.net()
                ),
                "corporate.founder.pending_offer",
                LegacyReasonCode::FounderStateRequiresConfirmation,
            );
            offers.push(offer);
        }
        offers
    }

    fn map_pending_offer(
        &mut self,
        row: &JsonObject,
        path: &str,
    ) -> Option<LegacyFounderPendingOffer> {
        let key = self.required_text(row, "key", path, true);
        let sector = self.optional_text(row, "sector", path, true);
        let fraction = self.required_unit_interval(row, "fraction", path);
        let total_shares = self.required_long(row, "total", path, false);
        let float_shares = self.required_long(row, "float", path, false);
        let fair = self.required_non_negative_decimal(row, "fair", path);
        let price = self.required_non_negative_decimal(row, "price", path);
        let gross = self.required_non_negative_decimal(row, "gross", path);
        let fee = self.required_non_negative_decimal(row, "fee", path);
        let net = self.required_non_negative_decimal(row, "net", path);
        let applied = self.required_non_negative_int(row, "applied", path, true);
        let list = self.required_non_negative_int(row, "list", path, true);
        let (
            Some(key),
            Some(fraction),
            Some(total_shares),
            Some(float_shares),
            Some(fair),
            Some(price),
            Some(gross),
            Some(fee),
            Some(net),
            Some(applied),
            Some(list),
        ) = (
            key,
            fraction,
            total_shares,
            float_shares,
            fair,
            price,
            gross,
            fee,
            net,
            applied,
            list,
        )
        else {
            return None;
        };
        match LegacyFounderPendingOffer::new(
            key,
            sector,
            fraction.canonical().to_owned(),
            total_shares,
            float_shares,
            fair.canonical().to_owned(),
            price.canonical().to_owned(),
            gross.canonical().to_owned(),
            fee.canonical().to_owned(),
            net.canonical().to_owned(),
            applied,
            list,
        ) {
            Ok(offer) => Some(offer),
            Err(message) => {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    path,
                    format!("Founder pending offer is invalid: {message}"),
                );
                None
            }
        }
    }

    fn map_day_map(
        &mut self,
        founder: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Vec<(String, i32)> {
        let path = format!("{parent_path}.{field}");
        if !founder.contains_key(field) {
            self.add_warning(
                LegacyReasonCode::FieldMissing,
                path,
                "Optional founder day map is absent; an empty map is used.",
            );
            return Vec::new();
        }
        let Some(object) = founder.get(field).and_then(JsonValue::as_object) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Founder day map must be a JSON object.",
            );
            return Vec::new();
        };
        let mut result = Vec::new();
        for (key, value) in object.iter() {
            let entry_path = member_path(&path, key);
            if is_blank_text(key) {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    entry_path,
                    "Founder day-map key must not be blank.",
                );
                continue;
            }
            let Some(decimal) = value.as_decimal() else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    entry_path,
                    "Founder day-map value must be an exact JSON integer.",
                );
                continue;
            };
            let Some(day) = decimal.exact_i32() else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    entry_path,
                    "Founder day-map value must be an exact 32-bit integer.",
                );
                continue;
            };
            if day < 0 {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    entry_path,
                    "Founder day-map value must be non-negative.",
                );
            } else {
                result.push((key.to_owned(), day));
            }
        }
        result
    }

    fn map_markets(&mut self, root: &JsonObject) {
        let Some(markets) = object_value(root, "markets") else {
            return;
        };
        self.scan_unknown_fields(markets, MARKET_FIELDS, "$.markets");
        self.scan_object_array_unknown_fields(markets, "instruments", "$.markets", COMPANY_FIELDS);
        self.add_warning(
            LegacyReasonCode::MarketStateRequiresConfirmation,
            "$.markets",
            "Legacy market aggregates need an explicit future mapping decision.",
        );
        self.add_item(
            LegacyImportCategory::Market,
            "markets",
            "$.markets",
            "REQUIRES_CONFIRMATION",
            LegacyReasonCode::MarketStateRequiresConfirmation,
        );
    }

    fn add_account_differences(&mut self, path: &str, value: &str, target: &str) {
        self.add_difference(path, value, target, LegacyReasonCode::OpeningBalanceFromV3);
    }

    fn required_object<'a>(
        &mut self,
        parent: &'a JsonObject,
        field: &str,
        _parent_path: &str,
        path: &str,
    ) -> Option<&'a JsonObject> {
        if !parent.contains_key(field) {
            self.add_blocker(
                LegacyReasonCode::FieldMissing,
                path,
                "Required object field is absent.",
            );
            return None;
        }
        let Some(object) = parent.get(field).and_then(JsonValue::as_object) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Required field must be a JSON object.",
            );
            return None;
        };
        Some(object)
    }

    fn required_array_size(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<usize> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            self.add_blocker(
                LegacyReasonCode::FieldMissing,
                path,
                "Required array field is absent.",
            );
            return None;
        }
        let Some(array) = parent.get(field).and_then(JsonValue::as_array) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Required field must be a JSON array.",
            );
            return None;
        };
        Some(array.len())
    }

    fn required_object_array<'a>(
        &mut self,
        parent: &'a JsonObject,
        field: &str,
        parent_path: &str,
        path: &str,
        required: bool,
    ) -> Vec<IndexedObject<'a>> {
        let values = self.optional_array(parent, field, parent_path, !required);
        let mut objects = Vec::new();
        for (row_index, value) in values.iter().enumerate() {
            if let Some(object) = value.as_object() {
                objects.push(IndexedObject {
                    index: row_index,
                    object,
                });
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    format!("{path}[{row_index}]"),
                    "Array entry must be a JSON object.",
                );
            }
        }
        objects
    }

    fn optional_array<'a>(
        &mut self,
        parent: &'a JsonObject,
        field: &str,
        parent_path: &str,
        missing_is_warning: bool,
    ) -> &'a [JsonValue] {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            if missing_is_warning {
                self.add_warning(
                    LegacyReasonCode::FieldMissing,
                    path,
                    "Optional array field is absent.",
                );
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldMissing,
                    path,
                    "Required array field is absent.",
                );
            }
            return &[];
        }
        let Some(array) = parent.get(field).and_then(JsonValue::as_array) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON array.",
            );
            return &[];
        };
        array
    }

    fn required_decimal(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<Decimal> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            self.add_blocker(
                LegacyReasonCode::FieldMissing,
                path,
                "Required decimal field is absent.",
            );
            return None;
        }
        let Some(value) = parent.get(field).and_then(JsonValue::as_decimal) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON number.",
            );
            return None;
        };
        Some(value.clone())
    }

    fn required_non_negative_decimal(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<Decimal> {
        let value = self.required_decimal(parent, field, parent_path)?;
        if value.is_negative() {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be non-negative.",
            );
            return None;
        }
        Some(value)
    }

    fn required_unit_interval(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<Decimal> {
        let value = self.required_decimal(parent, field, parent_path)?;
        if !value.is_unit_interval() {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be within the inclusive zero-to-one range.",
            );
            return None;
        }
        Some(value)
    }

    fn required_long(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        signed: bool,
    ) -> Option<i64> {
        let value = self.required_decimal(parent, field, parent_path)?;
        let Some(exact) = value.exact_i64() else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be an exact 64-bit integer.",
            );
            return None;
        };
        if !signed && exact < 0 {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be non-negative.",
            );
            return None;
        }
        Some(exact)
    }

    fn required_int(&mut self, parent: &JsonObject, field: &str, parent_path: &str) -> Option<i32> {
        let value = self.required_decimal(parent, field, parent_path)?;
        let exact = value.exact_i32();
        if exact.is_none() {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be an exact 32-bit integer.",
            );
        }
        exact
    }

    fn required_non_negative_int(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        allow_zero: bool,
    ) -> Option<i32> {
        let value = self.required_int(parent, field, parent_path)?;
        if value < 0 || (!allow_zero && value == 0) {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                if allow_zero {
                    "Field must be non-negative."
                } else {
                    "Field must be positive."
                },
            );
            return None;
        }
        Some(value)
    }

    fn required_text(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        required: bool,
    ) -> Option<String> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            self.add_blocker(
                if required {
                    LegacyReasonCode::FieldMissing
                } else {
                    LegacyReasonCode::FieldUnrecognized
                },
                path,
                "Required text field is absent.",
            );
            return None;
        }
        let Some(text) = parent.get(field).and_then(JsonValue::as_str) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON string.",
            );
            return None;
        };
        if is_blank_text(text) {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                path,
                "Field must not be blank.",
            );
            return None;
        }
        Some(text.to_owned())
    }

    fn optional_text(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        warn_when_missing: bool,
    ) -> Option<String> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            if warn_when_missing {
                self.add_warning(
                    LegacyReasonCode::FieldMissing,
                    path,
                    "Optional text field is absent.",
                );
            }
            return None;
        }
        let Some(text) = parent.get(field).and_then(JsonValue::as_str) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON string.",
            );
            return None;
        };
        if is_blank_text(text) {
            self.add_warning(
                LegacyReasonCode::FieldRangeInvalid,
                path,
                "Optional text field is blank.",
            );
            return None;
        }
        Some(text.to_owned())
    }

    fn optional_int(&mut self, parent: &JsonObject, field: &str, parent_path: &str) -> Option<i32> {
        if !parent.contains_key(field) {
            return None;
        }
        let path = format!("{parent_path}.{field}");
        let Some(value) = parent.get(field).and_then(JsonValue::as_decimal) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Optional field must be a JSON integer when present.",
            );
            return None;
        };
        let exact = value.exact_i32();
        if exact.is_none() {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Optional field must be an exact 32-bit integer when present.",
            );
        }
        exact
    }

    fn optional_string_array(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Vec<String> {
        let values = self.optional_array(parent, field, parent_path, true);
        let mut strings = Vec::new();
        for (value_index, value) in values.iter().enumerate() {
            let path = format!("{parent_path}.{field}[{value_index}]");
            let Some(text) = value.as_str() else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    path,
                    "Watch entry must be a string.",
                );
                continue;
            };
            if is_blank_text(text) {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    path,
                    "Watch entry must not be blank.",
                );
                continue;
            }
            strings.push(text.to_owned());
        }
        strings
    }

    fn add_blocker(
        &mut self,
        code: LegacyReasonCode,
        path: impl Into<String>,
        message: impl Into<String>,
    ) {
        add_finding(
            &mut self.blockers,
            LegacyImportFinding::new(code, path, message),
        );
    }

    fn add_warning(
        &mut self,
        code: LegacyReasonCode,
        path: impl Into<String>,
        message: impl Into<String>,
    ) {
        add_finding(
            &mut self.warnings,
            LegacyImportFinding::new(code, path, message),
        );
    }

    fn add_item(
        &mut self,
        category: LegacyImportCategory,
        stable_key: impl Into<String>,
        source_path: impl Into<String>,
        target_field: impl Into<String>,
        reason_code: LegacyReasonCode,
    ) {
        let item =
            LegacyImportItem::new(category, stable_key, source_path, target_field, reason_code);
        if !self.items.contains(&item) {
            self.items.push(item);
        }
    }

    fn add_difference(
        &mut self,
        source_path: impl Into<String>,
        source_value: impl Into<String>,
        target_projection: impl Into<String>,
        reason_code: LegacyReasonCode,
    ) {
        let difference =
            LegacyDifferenceEntry::new(source_path, source_value, target_projection, reason_code);
        if !self.differences.contains(&difference) {
            self.differences.push(difference);
        }
    }

    fn scan_unknown_fields(&mut self, object: &JsonObject, known_fields: &[&str], path: &str) {
        for (field, _) in object.iter() {
            if !known_fields.contains(&field) {
                self.add_warning(
                    LegacyReasonCode::FieldUnrecognized,
                    member_path(path, field),
                    "Field is outside the recognized v3 import contract and is retained as evidence.",
                );
            }
        }
    }

    fn scan_object_array_unknown_fields(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        known_fields: &[&str],
    ) {
        if !parent.contains_key(field) {
            return;
        }
        let path = format!("{parent_path}.{field}");
        let Some(rows) = parent.get(field).and_then(JsonValue::as_array) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Known object-array field must be a JSON array.",
            );
            return;
        };
        for (row_index, row) in rows.iter().enumerate() {
            let row_path = format!("{path}[{row_index}]");
            if let Some(object) = row.as_object() {
                self.scan_unknown_fields(object, known_fields, &row_path);
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    row_path,
                    "Known object-array row must be a JSON object.",
                );
            }
        }
    }

    fn optional_decimal_or_default(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        default_value: &str,
        omission_message: &str,
    ) -> Option<String> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            self.add_warning(LegacyReasonCode::FieldMissing, path, omission_message);
            return Some(default_value.to_owned());
        }
        let Some(value) = parent.get(field).and_then(JsonValue::as_decimal) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON number.",
            );
            return None;
        };
        Some(value.canonical().to_owned())
    }

    fn optional_non_negative_decimal_or_default(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        default_value: &str,
        omission_message: &str,
    ) -> Option<String> {
        let value = self.optional_decimal_or_default(
            parent,
            field,
            parent_path,
            default_value,
            omission_message,
        )?;
        if value.starts_with('-') {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be non-negative.",
            );
            return None;
        }
        Some(value)
    }

    fn optional_unit_interval_or_default(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        default_value: &str,
        omission_message: &str,
    ) -> Option<String> {
        let value = self.optional_decimal_or_default(
            parent,
            field,
            parent_path,
            default_value,
            omission_message,
        )?;
        if !ratio_in_unit_interval(&value) {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be within the inclusive zero-to-one range.",
            );
            return None;
        }
        Some(value)
    }

    fn optional_non_negative_int_or_default(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        default_value: i32,
        omission_message: &str,
    ) -> Option<i32> {
        let value = self.optional_int_or_default(
            parent,
            field,
            parent_path,
            default_value,
            omission_message,
        )?;
        if value < 0 {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field must be non-negative.",
            );
            return None;
        }
        Some(value)
    }

    fn optional_bounded_int_or_default(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        minimum: i32,
        default_value: i32,
    ) -> Option<i32> {
        let omission_message = format!(
            "v3 omits {field} for non-public companies; serializer default {default_value} is used."
        );
        let value = self.optional_int_or_default(
            parent,
            field,
            parent_path,
            default_value,
            &omission_message,
        )?;
        if value < minimum {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field is below its accepted minimum.",
            );
            return None;
        }
        Some(value)
    }

    fn optional_int_or_default(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        default_value: i32,
        omission_message: &str,
    ) -> Option<i32> {
        if !parent.contains_key(field) {
            self.add_warning(
                LegacyReasonCode::FieldMissing,
                format!("{parent_path}.{field}"),
                omission_message,
            );
            return Some(default_value);
        }
        self.required_int(parent, field, parent_path)
    }

    fn required_bounded_int(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
        minimum: i32,
    ) -> Option<i32> {
        let value = self.required_int(parent, field, parent_path)?;
        if value < minimum {
            self.add_blocker(
                LegacyReasonCode::FieldRangeInvalid,
                format!("{parent_path}.{field}"),
                "Field is below its accepted minimum.",
            );
            return None;
        }
        Some(value)
    }

    fn withheld_entries(
        &mut self,
        parent: &JsonObject,
        parent_path: &str,
        required: bool,
    ) -> Vec<LegacyWithheldEntry> {
        let path = format!("{parent_path}.withheld");
        if !parent.contains_key("withheld") {
            if required {
                self.add_blocker(
                    LegacyReasonCode::FieldMissing,
                    path,
                    "Required withheld array is absent.",
                );
            } else {
                self.add_warning(
                    LegacyReasonCode::FieldMissing,
                    path,
                    "v3 omits withheld for non-public companies; an empty array is used.",
                );
            }
            return Vec::new();
        }
        let Some(rows) = parent.get("withheld").and_then(JsonValue::as_array) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "withheld must be a JSON array.",
            );
            return Vec::new();
        };
        let mut entries = Vec::new();
        for (row_index, row) in rows.iter().enumerate() {
            let row_path = format!("{path}[{row_index}]");
            let Some(pair) = row.as_array() else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    row_path,
                    "Withheld entry must be a two-element JSON array.",
                );
                continue;
            };
            if pair.len() != 2 {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    row_path,
                    "Withheld entry must contain exactly [integerDay, decimalAmount].",
                );
                continue;
            }
            let (Some(day_value), Some(amount)) = (pair[0].as_decimal(), pair[1].as_decimal())
            else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    row_path,
                    "Withheld entry must contain exactly [integerDay, decimalAmount].",
                );
                continue;
            };
            let Some(day) = day_value.exact_i32() else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    format!("{row_path}[0]"),
                    "Withheld day must be an exact 32-bit integer.",
                );
                continue;
            };
            if day < 0 {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    format!("{row_path}[0]"),
                    "Withheld day must be non-negative.",
                );
                continue;
            }
            if amount.is_negative() {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    format!("{row_path}[1]"),
                    "Withheld amount must be non-negative.",
                );
                continue;
            }
            if let Ok(entry) =
                LegacyWithheldEntry::new(row_index, day, amount.canonical().to_owned())
            {
                entries.push(entry);
            }
        }
        entries
    }

    fn required_boolean(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<bool> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            self.add_blocker(
                LegacyReasonCode::FieldMissing,
                path,
                "Required Boolean field is absent.",
            );
            return None;
        }
        let Some(value) = parent.get(field).and_then(JsonValue::as_bool) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON boolean.",
            );
            return None;
        };
        Some(value)
    }

    fn required_text_allowing_blank(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<String> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            self.add_blocker(
                LegacyReasonCode::FieldMissing,
                path,
                "Required text field is absent.",
            );
            return None;
        }
        let Some(text) = parent.get(field).and_then(JsonValue::as_str) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON string.",
            );
            return None;
        };
        Some(text.to_owned())
    }

    fn required_decimal_map(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<Vec<(String, String)>> {
        let path = format!("{parent_path}.{field}");
        let object = self.required_object(parent, field, parent_path, &path)?;
        let mut values = Vec::new();
        let mut valid = true;
        for (key, value) in object.iter() {
            let entry_path = member_path(&path, key);
            if is_blank_text(key) {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    entry_path,
                    "Map key must not be blank.",
                );
                valid = false;
            } else if let Some(decimal) = value.as_decimal() {
                values.push((key.to_owned(), decimal.canonical().to_owned()));
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    entry_path,
                    "Map value must be a JSON number.",
                );
                valid = false;
            }
        }
        valid.then_some(values)
    }

    fn required_string_map(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<Vec<(String, String)>> {
        let path = format!("{parent_path}.{field}");
        let object = self.required_object(parent, field, parent_path, &path)?;
        let mut values = Vec::new();
        let mut valid = true;
        for (key, value) in object.iter() {
            let entry_path = member_path(&path, key);
            if is_blank_text(key) {
                self.add_blocker(
                    LegacyReasonCode::FieldRangeInvalid,
                    entry_path,
                    "Map key must not be blank.",
                );
                valid = false;
            } else if let Some(text) = value.as_str().filter(|text| !is_blank_text(text)) {
                values.push((key.to_owned(), text.to_owned()));
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    entry_path,
                    "Map value must be a non-blank JSON string.",
                );
                valid = false;
            }
        }
        valid.then_some(values)
    }

    fn required_integer_pair_map(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<Vec<(String, [i32; 2])>> {
        let path = format!("{parent_path}.{field}");
        let object = self.required_object(parent, field, parent_path, &path)?;
        let mut values = Vec::new();
        let mut valid = true;
        for (key, value) in object.iter() {
            let entry_path = member_path(&path, key);
            let Some(pair) = value.as_array() else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    entry_path,
                    "Streak value must be a two-element JSON array.",
                );
                valid = false;
                continue;
            };
            if pair.len() != 2 {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    entry_path,
                    "Streak value must contain exactly two integers.",
                );
                valid = false;
                continue;
            }
            let first = pair[0].as_decimal().and_then(Decimal::exact_i32);
            let second = pair[1].as_decimal().and_then(Decimal::exact_i32);
            if let (Some(first), Some(second)) = (first, second) {
                values.push((key.to_owned(), [first, second]));
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    entry_path,
                    "Streak values must be exact 32-bit integers.",
                );
                valid = false;
            }
        }
        valid.then_some(values)
    }

    fn required_string_array(
        &mut self,
        parent: &JsonObject,
        field: &str,
        parent_path: &str,
    ) -> Option<Vec<String>> {
        let path = format!("{parent_path}.{field}");
        if !parent.contains_key(field) {
            self.add_blocker(
                LegacyReasonCode::FieldMissing,
                path,
                "Required array field is absent.",
            );
            return None;
        }
        let Some(raw) = parent.get(field).and_then(JsonValue::as_array) else {
            self.add_blocker(
                LegacyReasonCode::FieldTypeInvalid,
                path,
                "Field must be a JSON array.",
            );
            return None;
        };
        let mut values = Vec::new();
        let mut valid = true;
        for (index, value) in raw.iter().enumerate() {
            let value_path = format!("{path}[{index}]");
            if let Some(text) = value.as_str().filter(|text| !is_blank_text(text)) {
                values.push(text.to_owned());
            } else {
                self.add_blocker(
                    LegacyReasonCode::FieldTypeInvalid,
                    value_path,
                    "Array value must be a non-blank JSON string.",
                );
                valid = false;
            }
        }
        valid.then_some(values)
    }
}

fn object_value<'a>(parent: &'a JsonObject, field: &str) -> Option<&'a JsonObject> {
    parent.get(field).and_then(JsonValue::as_object)
}

fn add_finding(destination: &mut Vec<LegacyImportFinding>, finding: LegacyImportFinding) {
    if !destination.contains(&finding) {
        destination.push(finding);
    }
}

fn has_any_field_except(object: &JsonObject, fields: &[&str], excluded: &str) -> bool {
    fields
        .iter()
        .any(|field| *field != excluded && object.contains_key(field))
}

fn is_blank_text(value: &str) -> bool {
    value.chars().all(|character| character <= '\u{20}')
}

fn ratio_in_unit_interval(value: &str) -> bool {
    if value.starts_with('-') {
        return false;
    }
    match value.split_once('.') {
        Some((integer, _)) => integer == "0",
        None => value == "0" || value == "1",
    }
}

fn member_path(parent_path: &str, field: &str) -> String {
    let mut simple = !field.is_empty();
    for (index, character) in field.chars().enumerate() {
        let valid = character.is_ascii_alphabetic()
            || character == '_'
            || (index > 0 && character.is_ascii_digit());
        if !valid {
            simple = false;
            break;
        }
    }
    if simple {
        format!("{parent_path}.{field}")
    } else {
        let escaped = field.replace('\\', "\\\\").replace('"', "\\\"");
        format!("{parent_path}[\"{escaped}\"]")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::java_str_cmp;

    #[test]
    fn member_path_uses_dot_only_for_ascii_identifier_keys() {
        assert_eq!(member_path("$", "valid_key2"), "$.valid_key2");
        assert_eq!(member_path("$", "2bad"), "$[\"2bad\"]");
        assert_eq!(member_path("$", "指数"), "$[\"指数\"]");
        assert_eq!(member_path("$", "a\"b\\c"), "$[\"a\\\"b\\\\c\"]");
    }

    #[test]
    fn java_string_order_matches_utf16_code_units() {
        let mut values = vec!["\u{e000}", "\u{10000}"];
        values.sort_by(|left, right| java_str_cmp(left, right));
        assert_eq!(values, vec!["\u{10000}", "\u{e000}"]);
    }
}
