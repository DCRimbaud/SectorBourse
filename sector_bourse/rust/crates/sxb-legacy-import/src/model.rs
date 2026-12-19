//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/src/model.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   定义 v3 只读预检的不可变预览、摘要、证据、原因码、迁移项和差异条目。
//!
//! 边界与不变量：
//!   类型不携带持久化或命令能力；集合在构造时过滤、排序并冻结，文本比较遵循 UTF-16 code-unit 顺序。
//!
//! 已知风险：
//!   新增原因码或摘要字段会扩展跨语言诊断契约，必须同步更新冻结向量和调用方。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use serde::ser::SerializeMap;
use serde::{Serialize, Serializer};
use sha2::{Digest, Sha256};
use std::cmp::Ordering;
use std::fmt::{Display, Formatter};

/// v3 源状态在持久化映射中的稳定键名。
pub const LEGACY_SOURCE_KEY: &str = "legacy_external_state";

pub(crate) fn java_str_cmp(left: &str, right: &str) -> Ordering {
    left.encode_utf16().cmp(right.encode_utf16())
}

fn is_blank(value: &str) -> bool {
    value.chars().all(|character| character <= '\u{20}')
}

/// 按键的 UTF-16 code-unit 顺序保存字符串键值对。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacyStringMap<V> {
    entries: Vec<(String, V)>,
}

impl<V> Default for LegacyStringMap<V> {
    fn default() -> Self {
        Self {
            entries: Vec::new(),
        }
    }
}

impl<V> LegacyStringMap<V> {
    pub(crate) fn from_entries(mut entries: Vec<(String, V)>) -> Self {
        entries.sort_by(|left, right| java_str_cmp(&left.0, &right.0));
        Self { entries }
    }

    /// 按精确字符串键查找值。
    #[must_use]
    pub fn get(&self, key: &str) -> Option<&V> {
        self.entries
            .binary_search_by(|entry| java_str_cmp(&entry.0, key))
            .ok()
            .map(|index| &self.entries[index].1)
    }

    /// 返回条目数量。
    #[must_use]
    pub fn len(&self) -> usize {
        self.entries.len()
    }

    /// 判断映射是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// 按稳定排序返回全部键值引用。
    pub fn iter(&self) -> impl Iterator<Item = (&str, &V)> {
        self.entries
            .iter()
            .map(|(key, value)| (key.as_str(), value))
    }
}

impl<V: Serialize> Serialize for LegacyStringMap<V> {
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: Serializer,
    {
        let mut map = serializer.serialize_map(Some(self.entries.len()))?;
        for (key, value) in &self.entries {
            map.serialize_entry(key, value)?;
        }
        map.end()
    }
}

/// 离线预检的稳定总体结论。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyImportStatus {
    /// 检查通过但仍需另行确认；该状态不授权写入。
    PreviewReady,
    /// 存在阻断项，不得产生任何持久化或业务副作用。
    Blocked,
}

impl LegacyImportStatus {
    /// 返回稳定大写标识。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::PreviewReady => "PREVIEW_READY",
            Self::Blocked => "BLOCKED",
        }
    }
}

/// 预检、警告和差异清单使用的稳定原因码。
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyReasonCode {
    /// 未提供 v3 状态值。
    LegacyKeyAbsent,
    /// 原文不是严格 JSON 对象。
    JsonSyntaxInvalid,
    /// 同一对象层出现重复键。
    JsonDuplicateKey,
    /// 缺少顶层 `version` 字段。
    VersionMissing,
    /// 源版本不是支持的 v3。
    VersionUnsupported,
    /// 所需字段缺失。
    FieldMissing,
    /// JSON 类型错误或无法由契约表示。
    FieldTypeInvalid,
    /// 数值或文本超出允许范围。
    FieldRangeInvalid,
    /// 两个源字段对同一身份给出冲突值。
    FieldConflict,
    /// 字段不属于已识别的 v3 契约。
    FieldUnrecognized,
    /// 集合中存在重复稳定身份。
    DuplicateIdentity,
    /// v3 没有可靠值，不能推测。
    FieldUnavailableInV3,
    /// 条件订单需要显式确认。
    ConditionalOrderRequiresConfirmation,
    /// 创始人报价或资格状态需要显式确认。
    FounderStateRequiresConfirmation,
    /// 市场汇总需要单独确认映射。
    MarketStateRequiresConfirmation,
    /// 价格期货需要单独确认合约映射。
    FutureContractRequiresConfirmation,
    /// 基金需要单独确认产品族映射。
    FundProductRequiresConfirmation,
    /// 预检不认识该品种类型。
    UnknownInstrumentKind,
    /// 头寸或订单引用了不存在的公司键。
    PositionReferenceUnresolved,
    /// 成交只保留为证据，不是迁移的财务真相。
    TradesNotMigratable,
    /// 账户历史只保留为证据，不是必需的财务真相。
    HistoryNotMigratable,
    /// 现金余额将由期初余额投影表达。
    OpeningBalanceFromV3,
    /// 净头寸将保留为只读旧版证据。
    LegacyPositionFromV3,
    /// 公司状态将保留为只读旧版证据。
    LegacyCompanyFromV3,
}

impl LegacyReasonCode {
    /// 返回与诊断排序一致的稳定名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::LegacyKeyAbsent => "LEGACY_KEY_ABSENT",
            Self::JsonSyntaxInvalid => "JSON_SYNTAX_INVALID",
            Self::JsonDuplicateKey => "JSON_DUPLICATE_KEY",
            Self::VersionMissing => "VERSION_MISSING",
            Self::VersionUnsupported => "VERSION_UNSUPPORTED",
            Self::FieldMissing => "FIELD_MISSING",
            Self::FieldTypeInvalid => "FIELD_TYPE_INVALID",
            Self::FieldRangeInvalid => "FIELD_RANGE_INVALID",
            Self::FieldConflict => "FIELD_CONFLICT",
            Self::FieldUnrecognized => "FIELD_UNRECOGNIZED",
            Self::DuplicateIdentity => "DUPLICATE_IDENTITY",
            Self::FieldUnavailableInV3 => "FIELD_UNAVAILABLE_IN_V3",
            Self::ConditionalOrderRequiresConfirmation => "CONDITIONAL_ORDER_REQUIRES_CONFIRMATION",
            Self::FounderStateRequiresConfirmation => "FOUNDER_STATE_REQUIRES_CONFIRMATION",
            Self::MarketStateRequiresConfirmation => "MARKET_STATE_REQUIRES_CONFIRMATION",
            Self::FutureContractRequiresConfirmation => "FUTURE_CONTRACT_REQUIRES_CONFIRMATION",
            Self::FundProductRequiresConfirmation => "FUND_PRODUCT_REQUIRES_CONFIRMATION",
            Self::UnknownInstrumentKind => "UNKNOWN_INSTRUMENT_KIND",
            Self::PositionReferenceUnresolved => "POSITION_REFERENCE_UNRESOLVED",
            Self::TradesNotMigratable => "TRADES_NOT_MIGRATABLE",
            Self::HistoryNotMigratable => "HISTORY_NOT_MIGRATABLE",
            Self::OpeningBalanceFromV3 => "OPENING_BALANCE_FROM_V3",
            Self::LegacyPositionFromV3 => "LEGACY_POSITION_FROM_V3",
            Self::LegacyCompanyFromV3 => "LEGACY_COMPANY_FROM_V3",
        }
    }
}

impl Display for LegacyReasonCode {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.as_str())
    }
}

impl Ord for LegacyReasonCode {
    fn cmp(&self, other: &Self) -> Ordering {
        self.as_str().cmp(other.as_str())
    }
}

impl PartialOrd for LegacyReasonCode {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

/// 迁移清单条目的业务类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyImportCategory {
    /// 现金、负债或账户汇总。
    Account,
    /// 有符号净头寸。
    Position,
    /// 条件订单。
    Order,
    /// 上市或退市公司。
    Company,
    /// 创始人报价或资格状态。
    Founder,
    /// 市场汇总状态。
    Market,
    /// 历史成交行。
    Trades,
    /// 历史账户曲线。
    History,
}

impl LegacyImportCategory {
    /// 返回稳定大写标识。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Account => "ACCOUNT",
            Self::Position => "POSITION",
            Self::Order => "ORDER",
            Self::Company => "COMPANY",
            Self::Founder => "FOUNDER",
            Self::Market => "MARKET",
            Self::Trades => "TRADES",
            Self::History => "HISTORY",
        }
    }
}

/// 预检所读取原文的不可变证据。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacySourceEvidence {
    raw_java_string: String,
    sha256_utf8: String,
    java_chars: u64,
    utf8_bytes: u64,
}

impl LegacySourceEvidence {
    pub(crate) fn capture(raw_java_string: &str) -> Self {
        let digest = Sha256::digest(raw_java_string.as_bytes());
        let mut sha256_utf8 = String::from("sha256:");
        for byte in digest {
            use std::fmt::Write as _;
            let _ = write!(&mut sha256_utf8, "{byte:02x}");
        }
        Self {
            raw_java_string: raw_java_string.to_owned(),
            sha256_utf8,
            java_chars: raw_java_string.encode_utf16().count() as u64,
            utf8_bytes: raw_java_string.len() as u64,
        }
    }

    /// 返回规范源键名。
    #[must_use]
    pub const fn source_key(&self) -> &'static str {
        LEGACY_SOURCE_KEY
    }

    /// 返回未经规范化的精确源文本。
    #[must_use]
    pub fn raw_java_string(&self) -> &str {
        &self.raw_java_string
    }

    /// 返回原文的精确 UTF-8 字节。
    #[must_use]
    pub fn exact_utf8_bytes(&self) -> &[u8] {
        self.raw_java_string.as_bytes()
    }

    /// 返回带 `sha256:` 前缀的小写摘要。
    #[must_use]
    pub fn sha256_utf8(&self) -> &str {
        &self.sha256_utf8
    }

    /// 返回原文 UTF-16 code-unit 数量。
    #[must_use]
    pub const fn java_chars(&self) -> u64 {
        self.java_chars
    }

    /// 返回原文 UTF-8 字节数。
    #[must_use]
    pub const fn utf8_bytes(&self) -> u64 {
        self.utf8_bytes
    }
}

/// 无条件 v3 根字段的不可变摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyRootSummary {
    version: i32,
    seed: i64,
    day: i32,
    moment: i64,
    started: bool,
    start_timestamp: i64,
    start_day_fraction: String,
    start_cycle: i32,
    start_month: i32,
    start_day: i32,
    revenue_mode: String,
    average_values: LegacyStringMap<LegacyStringMap<String>>,
    streaks: LegacyStringMap<[i32; 2]>,
    owners: LegacyStringMap<String>,
    codes: Vec<String>,
    listed_count: usize,
    delisted_count: usize,
    news_count: usize,
}

impl LegacyRootSummary {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        version: i32,
        seed: i64,
        day: i32,
        moment: i64,
        started: bool,
        start_timestamp: i64,
        start_day_fraction: String,
        start_cycle: i32,
        start_month: i32,
        start_day: i32,
        revenue_mode: String,
        average_values: Vec<(String, LegacyStringMap<String>)>,
        streaks: Vec<(String, [i32; 2])>,
        owners: Vec<(String, String)>,
        codes: Vec<String>,
        listed_count: usize,
        delisted_count: usize,
        news_count: usize,
    ) -> Result<Self, &'static str> {
        if is_blank(&start_day_fraction) {
            return Err("startDayFraction must not be blank");
        }
        for (field, values) in &average_values {
            if is_blank(field) {
                return Err("average field must not be blank");
            }
            for (key, value) in values.iter() {
                if is_blank(key) || is_blank(value) {
                    return Err("map key must not be blank");
                }
            }
        }
        for (key, _) in &streaks {
            if is_blank(key) {
                return Err("streak key must not be blank");
            }
        }
        for (key, value) in &owners {
            if is_blank(key) || is_blank(value) {
                return Err("map key must not be blank");
            }
        }
        if codes.iter().any(|value| is_blank(value)) {
            return Err("list value must not be blank");
        }
        Ok(Self {
            version,
            seed,
            day,
            moment,
            started,
            start_timestamp,
            start_day_fraction,
            start_cycle,
            start_month,
            start_day,
            revenue_mode,
            average_values: LegacyStringMap::from_entries(average_values),
            streaks: LegacyStringMap::from_entries(streaks),
            owners: LegacyStringMap::from_entries(owners),
            codes,
            listed_count,
            delisted_count,
            news_count,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn version(&self) -> i32 {
        self.version
    }
    /// 返回确定性市场种子。
    #[must_use]
    pub const fn seed(&self) -> i64 {
        self.seed
    }
    /// 返回当前游戏日。
    #[must_use]
    pub const fn day(&self) -> i32 {
        self.day
    }
    /// 返回当前游戏 tick。
    #[must_use]
    pub const fn moment(&self) -> i64 {
        self.moment
    }
    /// 返回交易所是否已启动。
    #[must_use]
    pub const fn started(&self) -> bool {
        self.started
    }
    /// 返回启动时间戳。
    #[must_use]
    pub const fn start_timestamp(&self) -> i64 {
        self.start_timestamp
    }
    /// 返回启动日小数比例文本。
    #[must_use]
    pub fn start_day_fraction(&self) -> &str {
        &self.start_day_fraction
    }
    /// 返回启动周期。
    #[must_use]
    pub const fn start_cycle(&self) -> i32 {
        self.start_cycle
    }
    /// 返回启动月份。
    #[must_use]
    pub const fn start_month(&self) -> i32 {
        self.start_month
    }
    /// 返回启动日。
    #[must_use]
    pub const fn start_day(&self) -> i32 {
        self.start_day
    }
    /// 返回收入模式文本。
    #[must_use]
    pub fn revenue_mode(&self) -> &str {
        &self.revenue_mode
    }
    /// 返回八组 EMA 历史表。
    #[must_use]
    pub fn average_values(&self) -> &LegacyStringMap<LegacyStringMap<String>> {
        &self.average_values
    }
    /// 返回指定字段和键的 EMA 文本。
    #[must_use]
    pub fn average_value(&self, field: &str, key: &str) -> Option<&str> {
        self.average_values
            .get(field)
            .and_then(|values| values.get(key))
            .map(String::as_str)
    }
    /// 返回 streak 映射。
    #[must_use]
    pub fn streaks(&self) -> &LegacyStringMap<[i32; 2]> {
        &self.streaks
    }
    /// 返回殖民地所有者映射。
    #[must_use]
    pub fn owners(&self) -> &LegacyStringMap<String> {
        &self.owners
    }
    /// 返回展示代码列表。
    #[must_use]
    pub fn codes(&self) -> &[String] {
        &self.codes
    }
    /// 返回上市行数。
    #[must_use]
    pub const fn listed_count(&self) -> usize {
        self.listed_count
    }
    /// 返回退市行数。
    #[must_use]
    pub const fn delisted_count(&self) -> usize {
        self.delisted_count
    }
    /// 返回新闻行数。
    #[must_use]
    pub const fn news_count(&self) -> usize {
        self.news_count
    }
}

/// 账户金额、计数和 watch 键的只读摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyAccountSummary {
    cash: String,
    loan: String,
    debt: String,
    realized: String,
    dividends: String,
    interest: String,
    fees: String,
    deposited: String,
    withdrawn: String,
    day_start_equity: String,
    flow_today: String,
    liquidations: i32,
    next_order: i32,
    position_count: usize,
    order_count: usize,
    trade_count: usize,
    history_point_count: usize,
    watch: Vec<String>,
}

impl LegacyAccountSummary {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        cash: String,
        loan: String,
        debt: String,
        realized: String,
        dividends: String,
        interest: String,
        fees: String,
        deposited: String,
        withdrawn: String,
        day_start_equity: String,
        flow_today: String,
        liquidations: i32,
        next_order: i32,
        position_count: usize,
        order_count: usize,
        trade_count: usize,
        history_point_count: usize,
        watch: Vec<String>,
    ) -> Result<Self, &'static str> {
        for value in [
            &cash, &loan, &debt, &dividends, &interest, &fees, &deposited, &withdrawn,
        ] {
            if value.starts_with('-') {
                return Err("account amount must be non-negative");
            }
        }
        if watch.iter().any(|key| is_blank(key)) {
            return Err("watch keys must not be blank");
        }
        Ok(Self {
            cash,
            loan,
            debt,
            realized,
            dividends,
            interest,
            fees,
            deposited,
            withdrawn,
            day_start_equity,
            flow_today,
            liquidations,
            next_order,
            position_count,
            order_count,
            trade_count,
            history_point_count,
            watch,
        })
    }

    /// 返回可用现金文本。
    #[must_use]
    pub fn cash(&self) -> &str {
        &self.cash
    }
    /// 返回保证金贷款文本。
    #[must_use]
    pub fn loan(&self) -> &str {
        &self.loan
    }
    /// 返回无担保债务文本。
    #[must_use]
    pub fn debt(&self) -> &str {
        &self.debt
    }
    /// 返回已实现盈亏文本。
    #[must_use]
    pub fn realized(&self) -> &str {
        &self.realized
    }
    /// 返回累计分红文本。
    #[must_use]
    pub fn dividends(&self) -> &str {
        &self.dividends
    }
    /// 返回累计利息文本。
    #[must_use]
    pub fn interest(&self) -> &str {
        &self.interest
    }
    /// 返回累计费用文本。
    #[must_use]
    pub fn fees(&self) -> &str {
        &self.fees
    }
    /// 返回累计存入金额文本。
    #[must_use]
    pub fn deposited(&self) -> &str {
        &self.deposited
    }
    /// 返回累计取出金额文本。
    #[must_use]
    pub fn withdrawn(&self) -> &str {
        &self.withdrawn
    }
    /// 返回当日起始权益文本。
    #[must_use]
    pub fn day_start_equity(&self) -> &str {
        &self.day_start_equity
    }
    /// 返回当日净资金流文本。
    #[must_use]
    pub fn flow_today(&self) -> &str {
        &self.flow_today
    }
    /// 返回强平事件计数。
    #[must_use]
    pub const fn liquidations(&self) -> i32 {
        self.liquidations
    }
    /// 返回下一个条件订单编号。
    #[must_use]
    pub const fn next_order(&self) -> i32 {
        self.next_order
    }
    /// 返回解析的头寸数。
    #[must_use]
    pub const fn position_count(&self) -> usize {
        self.position_count
    }
    /// 返回解析的条件订单数。
    #[must_use]
    pub const fn order_count(&self) -> usize {
        self.order_count
    }
    /// 返回保留的成交行数。
    #[must_use]
    pub const fn trade_count(&self) -> usize {
        self.trade_count
    }
    /// 返回保留的账户曲线点数。
    #[must_use]
    pub const fn history_point_count(&self) -> usize {
        self.history_point_count
    }
    /// 返回 watch 键列表。
    #[must_use]
    pub fn watch(&self) -> &[String] {
        &self.watch
    }
}

/// 净头寸的有符号方向。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyPositionDirection {
    /// 零或正股数。
    Long,
    /// 负股数。
    Short,
}

/// 单个净头寸的只读摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyPositionSummary {
    key: String,
    code: String,
    shares: i64,
    cost: String,
}

impl LegacyPositionSummary {
    pub(crate) fn new(
        key: String,
        code: String,
        shares: i64,
        cost: String,
    ) -> Result<Self, String> {
        if is_blank(&key) {
            return Err("key must not be blank".to_owned());
        }
        if is_blank(&code) {
            return Err("code must not be blank".to_owned());
        }
        if cost.starts_with('-') {
            return Err("cost must be non-negative".to_owned());
        }
        Ok(Self {
            key,
            code,
            shares,
            cost,
        })
    }

    /// 返回品种键。
    #[must_use]
    pub fn key(&self) -> &str {
        &self.key
    }
    /// 返回展示代码。
    #[must_use]
    pub fn code(&self) -> &str {
        &self.code
    }
    /// 返回有符号股数。
    #[must_use]
    pub const fn shares(&self) -> i64 {
        self.shares
    }
    /// 返回多空方向。
    #[must_use]
    pub const fn direction(&self) -> LegacyPositionDirection {
        if self.shares < 0 {
            LegacyPositionDirection::Short
        } else {
            LegacyPositionDirection::Long
        }
    }
    /// 返回规范平均成本文本。
    #[must_use]
    pub fn cost(&self) -> &str {
        &self.cost
    }
}

/// 留存利润数组中的一个条目。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyWithheldEntry {
    source_index: usize,
    day: i32,
    amount: String,
}

impl LegacyWithheldEntry {
    pub(crate) fn new(source_index: usize, day: i32, amount: String) -> Result<Self, &'static str> {
        if day < 0 {
            return Err("withholding day must be non-negative");
        }
        if amount.starts_with('-') {
            return Err("withholding amount must be non-negative");
        }
        Ok(Self {
            source_index,
            day,
            amount,
        })
    }

    /// 返回原始数组索引。
    #[must_use]
    pub const fn source_index(&self) -> usize {
        self.source_index
    }
    /// 返回留存月份号。
    #[must_use]
    pub const fn day(&self) -> i32 {
        self.day
    }
    /// 返回规范非负金额文本。
    #[must_use]
    pub fn amount(&self) -> &str {
        &self.amount
    }
}

/// 上市或退市公司的只读摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyCompanySummary {
    key: String,
    code: String,
    kind: String,
    sector: String,
    faction: String,
    listed_day: i32,
    shares: i64,
    price: String,
    fair: String,
    previous_close: String,
    ipo_price: String,
    float_fraction: String,
    paid_total: String,
    raised: String,
    base_profit: String,
    report_ratio: String,
    shell_months: i32,
    period_start: i32,
    offer_ban_until: i32,
    withheld: Vec<LegacyWithheldEntry>,
    delisted: bool,
    delisted_day: Option<i32>,
    delist_reason: String,
}

impl LegacyCompanySummary {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        key: String,
        code: String,
        kind: Option<String>,
        sector: Option<String>,
        faction: Option<String>,
        listed_day: i32,
        shares: i64,
        price: String,
        fair: String,
        previous_close: String,
        ipo_price: String,
        float_fraction: String,
        paid_total: String,
        raised: String,
        base_profit: String,
        report_ratio: String,
        shell_months: i32,
        period_start: i32,
        offer_ban_until: i32,
        mut withheld: Vec<LegacyWithheldEntry>,
        delisted: bool,
        delisted_day: i32,
        delist_reason: Option<String>,
    ) -> Result<Self, String> {
        let kind = kind.unwrap_or_else(|| "stock".to_owned());
        if is_blank(&key) {
            return Err("key must not be blank".to_owned());
        }
        if is_blank(&code) {
            return Err("code must not be blank".to_owned());
        }
        if is_blank(&kind) {
            return Err("kind must not be blank".to_owned());
        }
        let sector = optional_text_value(sector, "sector")?;
        let faction = optional_text_value(faction, "faction")?;
        if shares < 0 {
            return Err("shares must be non-negative".to_owned());
        }
        for (value, name) in [
            (&price, "price"),
            (&fair, "fair"),
            (&previous_close, "previousClose"),
            (&ipo_price, "ipoPrice"),
            (&paid_total, "paidTotal"),
            (&raised, "raised"),
        ] {
            if value.starts_with('-') {
                return Err(format!("{name} must be non-negative"));
            }
        }
        if !ratio_in_unit_interval(&float_fraction) {
            return Err("floatFraction must be within zero and one".to_owned());
        }
        if !ratio_in_unit_interval(&report_ratio) {
            return Err("reportRatio must be within zero and one".to_owned());
        }
        if shell_months < 0 || period_start < -1 || offer_ban_until < 0 {
            return Err(
                "shell, period, and offer-ban values are outside their accepted ranges".to_owned(),
            );
        }
        withheld.sort_by(|left, right| {
            left.source_index
                .cmp(&right.source_index)
                .then_with(|| java_str_cmp(&left.amount, &right.amount))
        });
        let delisted_day = (delisted_day >= 0).then_some(delisted_day);
        Ok(Self {
            key,
            code,
            kind,
            sector,
            faction,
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
            withheld,
            delisted,
            delisted_day,
            delist_reason: optional_text_value(delist_reason, "delistReason")?,
        })
    }

    /// 返回公司键。
    #[must_use]
    pub fn key(&self) -> &str {
        &self.key
    }
    /// 返回展示代码。
    #[must_use]
    pub fn code(&self) -> &str {
        &self.code
    }
    /// 返回品种类型。
    #[must_use]
    pub fn kind(&self) -> &str {
        &self.kind
    }
    /// 返回行业板块。
    #[must_use]
    pub fn sector(&self) -> &str {
        &self.sector
    }
    /// 返回阵营标识。
    #[must_use]
    pub fn faction(&self) -> &str {
        &self.faction
    }
    /// 返回上市游戏日。
    #[must_use]
    pub const fn listed_day(&self) -> i32 {
        self.listed_day
    }
    /// 返回非负总股数。
    #[must_use]
    pub const fn shares(&self) -> i64 {
        self.shares
    }
    /// 返回当前价格文本。
    #[must_use]
    pub fn price(&self) -> &str {
        &self.price
    }
    /// 返回公允价值文本。
    #[must_use]
    pub fn fair(&self) -> &str {
        &self.fair
    }
    /// 返回前收盘价文本。
    #[must_use]
    pub fn previous_close(&self) -> &str {
        &self.previous_close
    }
    /// 返回 IPO 价格文本。
    #[must_use]
    pub fn ipo_price(&self) -> &str {
        &self.ipo_price
    }
    /// 返回公开流通比例文本。
    #[must_use]
    pub fn float_fraction(&self) -> &str {
        &self.float_fraction
    }
    /// 返回累计支付金额文本。
    #[must_use]
    pub fn paid_total(&self) -> &str {
        &self.paid_total
    }
    /// 返回募集金额文本。
    #[must_use]
    pub fn raised(&self) -> &str {
        &self.raised
    }
    /// 返回基础利润文本。
    #[must_use]
    pub fn base_profit(&self) -> &str {
        &self.base_profit
    }
    /// 返回报告利润比例文本。
    #[must_use]
    pub fn report_ratio(&self) -> &str {
        &self.report_ratio
    }
    /// 返回连续空壳月数。
    #[must_use]
    pub const fn shell_months(&self) -> i32 {
        self.shell_months
    }
    /// 返回当前报告期起点。
    #[must_use]
    pub const fn period_start(&self) -> i32 {
        self.period_start
    }
    /// 返回发行禁令截止日。
    #[must_use]
    pub const fn offer_ban_until(&self) -> i32 {
        self.offer_ban_until
    }
    /// 返回按源索引排序的留存条目。
    #[must_use]
    pub fn withheld(&self) -> &[LegacyWithheldEntry] {
        &self.withheld
    }
    /// 返回该行是否属于退市状态。
    #[must_use]
    pub const fn is_delisted(&self) -> bool {
        self.delisted
    }
    /// 返回可选退市日。
    #[must_use]
    pub const fn delisted_day(&self) -> Option<i32> {
        self.delisted_day
    }
    /// 返回退市原因文本。
    #[must_use]
    pub fn delist_reason(&self) -> &str {
        &self.delist_reason
    }
}

fn optional_text_value(value: Option<String>, name: &str) -> Result<String, String> {
    match value {
        None => Ok(String::new()),
        Some(value) if is_blank(&value) => Err(format!("{name} must not be blank")),
        Some(value) => Ok(value),
    }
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

/// 创始人待处理发行报价。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyFounderPendingOffer {
    key: String,
    sector: String,
    fraction: String,
    total_shares: i64,
    float_shares: i64,
    fair_price: String,
    offer_price: String,
    gross: String,
    fee: String,
    net: String,
    applied_day: i32,
    list_day: i32,
}

impl LegacyFounderPendingOffer {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        key: String,
        sector: Option<String>,
        fraction: String,
        total_shares: i64,
        float_shares: i64,
        fair_price: String,
        offer_price: String,
        gross: String,
        fee: String,
        net: String,
        applied_day: i32,
        list_day: i32,
    ) -> Result<Self, String> {
        if is_blank(&key) {
            return Err("key must not be blank".to_owned());
        }
        if !ratio_in_unit_interval(&fraction) {
            return Err("fraction must be within zero and one".to_owned());
        }
        if total_shares < 0 || float_shares < 0 {
            return Err("share counts must be non-negative".to_owned());
        }
        for (value, name) in [
            (&fair_price, "fairPrice"),
            (&offer_price, "offerPrice"),
            (&gross, "gross"),
            (&fee, "fee"),
            (&net, "net"),
        ] {
            if value.starts_with('-') {
                return Err(format!("{name} must be non-negative"));
            }
        }
        if applied_day < 0 || list_day < 0 {
            return Err("pending-offer days must be non-negative".to_owned());
        }
        Ok(Self {
            key,
            sector: sector.unwrap_or_default(),
            fraction,
            total_shares,
            float_shares,
            fair_price,
            offer_price,
            gross,
            fee,
            net,
            applied_day,
            list_day,
        })
    }

    /// 返回公司键。
    #[must_use]
    pub fn key(&self) -> &str {
        &self.key
    }
    /// 返回板块文本。
    #[must_use]
    pub fn sector(&self) -> &str {
        &self.sector
    }
    /// 返回发行比例文本。
    #[must_use]
    pub fn fraction(&self) -> &str {
        &self.fraction
    }
    /// 返回发行后总股数。
    #[must_use]
    pub const fn total_shares(&self) -> i64 {
        self.total_shares
    }
    /// 返回发行后流通股数。
    #[must_use]
    pub const fn float_shares(&self) -> i64 {
        self.float_shares
    }
    /// 返回公允价值文本。
    #[must_use]
    pub fn fair_price(&self) -> &str {
        &self.fair_price
    }
    /// 返回发行价文本。
    #[must_use]
    pub fn offer_price(&self) -> &str {
        &self.offer_price
    }
    /// 返回毛收入文本。
    #[must_use]
    pub fn gross(&self) -> &str {
        &self.gross
    }
    /// 返回费用文本。
    #[must_use]
    pub fn fee(&self) -> &str {
        &self.fee
    }
    /// 返回净收入文本。
    #[must_use]
    pub fn net(&self) -> &str {
        &self.net
    }
    /// 返回生效游戏日。
    #[must_use]
    pub const fn applied_day(&self) -> i32 {
        self.applied_day
    }
    /// 返回计划上市游戏日。
    #[must_use]
    pub const fn list_day(&self) -> i32 {
        self.list_day
    }
}

/// 创始人报价、首次出现日和禁售截止日摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyFounderSummary {
    pending: Vec<LegacyFounderPendingOffer>,
    since: LegacyStringMap<i32>,
    ban: LegacyStringMap<i32>,
}

impl LegacyFounderSummary {
    pub(crate) fn new(
        mut pending: Vec<LegacyFounderPendingOffer>,
        since: Vec<(String, i32)>,
        ban: Vec<(String, i32)>,
    ) -> Result<Self, &'static str> {
        pending.sort_by(|left, right| {
            java_str_cmp(&left.key, &right.key)
                .then_with(|| java_str_cmp(&left.sector, &right.sector))
        });
        for (key, value) in since.iter().chain(ban.iter()) {
            if is_blank(key) || *value < 0 {
                return Err("founder day maps require non-blank keys and days");
            }
        }
        Ok(Self {
            pending,
            since: LegacyStringMap::from_entries(since),
            ban: LegacyStringMap::from_entries(ban),
        })
    }

    /// 返回按公司键和板块排序的待处理报价。
    #[must_use]
    pub fn pending(&self) -> &[LegacyFounderPendingOffer] {
        &self.pending
    }
    /// 返回首次出现日映射。
    #[must_use]
    pub fn since(&self) -> &LegacyStringMap<i32> {
        &self.since
    }
    /// 返回禁售截止日映射。
    #[must_use]
    pub fn ban(&self) -> &LegacyStringMap<i32> {
        &self.ban
    }
}

/// 字段级阻断或警告。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyImportFinding {
    code: LegacyReasonCode,
    path: String,
    message: String,
}

impl LegacyImportFinding {
    pub(crate) fn new(
        code: LegacyReasonCode,
        path: impl Into<String>,
        message: impl Into<String>,
    ) -> Self {
        Self {
            code,
            path: path.into(),
            message: message.into(),
        }
    }

    /// 返回稳定原因码。
    #[must_use]
    pub const fn code(&self) -> LegacyReasonCode {
        self.code
    }
    /// 返回 JSON 风格诊断路径。
    #[must_use]
    pub fn path(&self) -> &str {
        &self.path
    }
    /// 返回诊断文本。
    #[must_use]
    pub fn message(&self) -> &str {
        &self.message
    }
}

/// 一个可迁移字段组的只读说明。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyImportItem {
    category: LegacyImportCategory,
    stable_key: String,
    source_path: String,
    target_field: String,
    reason_code: LegacyReasonCode,
}

impl LegacyImportItem {
    pub(crate) fn new(
        category: LegacyImportCategory,
        stable_key: impl Into<String>,
        source_path: impl Into<String>,
        target_field: impl Into<String>,
        reason_code: LegacyReasonCode,
    ) -> Self {
        Self {
            category,
            stable_key: stable_key.into(),
            source_path: source_path.into(),
            target_field: target_field.into(),
            reason_code,
        }
    }

    /// 返回业务类别。
    #[must_use]
    pub const fn category(&self) -> LegacyImportCategory {
        self.category
    }
    /// 返回跨运行稳定身份。
    #[must_use]
    pub fn stable_key(&self) -> &str {
        &self.stable_key
    }
    /// 返回源路径。
    #[must_use]
    pub fn source_path(&self) -> &str {
        &self.source_path
    }
    /// 返回目标投影或处置标签。
    #[must_use]
    pub fn target_field(&self) -> &str {
        &self.target_field
    }
    /// 返回迁移原因码。
    #[must_use]
    pub const fn reason_code(&self) -> LegacyReasonCode {
        self.reason_code
    }
}

/// 源值到目标投影的差异审计条目。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyDifferenceEntry {
    source_path: String,
    source_value: String,
    target_projection: String,
    reason_code: LegacyReasonCode,
}

impl LegacyDifferenceEntry {
    pub(crate) fn new(
        source_path: impl Into<String>,
        source_value: impl Into<String>,
        target_projection: impl Into<String>,
        reason_code: LegacyReasonCode,
    ) -> Self {
        Self {
            source_path: source_path.into(),
            source_value: source_value.into(),
            target_projection: target_projection.into(),
            reason_code,
        }
    }

    /// 返回源路径。
    #[must_use]
    pub fn source_path(&self) -> &str {
        &self.source_path
    }
    /// 返回规范化源值摘要。
    #[must_use]
    pub fn source_value(&self) -> &str {
        &self.source_value
    }
    /// 返回目标投影名称。
    #[must_use]
    pub fn target_projection(&self) -> &str {
        &self.target_projection
    }
    /// 返回差异原因码。
    #[must_use]
    pub const fn reason_code(&self) -> LegacyReasonCode {
        self.reason_code
    }
}

/// v3 只读预检的完整不可变结果。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyImportPreview {
    status: LegacyImportStatus,
    source_evidence: Option<LegacySourceEvidence>,
    source_version: Option<i32>,
    root_summary: Option<LegacyRootSummary>,
    account: Option<LegacyAccountSummary>,
    positions: Vec<LegacyPositionSummary>,
    companies: Vec<LegacyCompanySummary>,
    founder: Option<LegacyFounderSummary>,
    blockers: Vec<LegacyImportFinding>,
    warnings: Vec<LegacyImportFinding>,
    migratable_items: Vec<LegacyImportItem>,
    differences: Vec<LegacyDifferenceEntry>,
}

impl LegacyImportPreview {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        source_evidence: Option<LegacySourceEvidence>,
        source_version: Option<i32>,
        root_summary: Option<LegacyRootSummary>,
        account: Option<LegacyAccountSummary>,
        mut positions: Vec<LegacyPositionSummary>,
        mut companies: Vec<LegacyCompanySummary>,
        founder: Option<LegacyFounderSummary>,
        mut blockers: Vec<LegacyImportFinding>,
        mut warnings: Vec<LegacyImportFinding>,
        mut migratable_items: Vec<LegacyImportItem>,
        mut differences: Vec<LegacyDifferenceEntry>,
    ) -> Self {
        positions.sort_by(|left, right| {
            java_str_cmp(&left.key, &right.key).then_with(|| java_str_cmp(&left.code, &right.code))
        });
        companies.sort_by(|left, right| {
            java_str_cmp(&left.key, &right.key).then_with(|| java_str_cmp(&left.code, &right.code))
        });
        let finding_order = |left: &LegacyImportFinding, right: &LegacyImportFinding| {
            java_str_cmp(&left.path, &right.path)
                .then_with(|| left.code.as_str().cmp(right.code.as_str()))
                .then_with(|| java_str_cmp(&left.message, &right.message))
        };
        blockers.sort_by(finding_order);
        warnings.sort_by(finding_order);
        migratable_items.sort_by(|left, right| {
            java_str_cmp(&left.source_path, &right.source_path)
                .then_with(|| java_str_cmp(&left.stable_key, &right.stable_key))
                .then_with(|| java_str_cmp(&left.target_field, &right.target_field))
                .then_with(|| left.reason_code.as_str().cmp(right.reason_code.as_str()))
        });
        differences.sort_by(|left, right| {
            java_str_cmp(&left.source_path, &right.source_path)
                .then_with(|| java_str_cmp(&left.target_projection, &right.target_projection))
                .then_with(|| java_str_cmp(&left.source_value, &right.source_value))
        });
        let status = if blockers.is_empty() {
            LegacyImportStatus::PreviewReady
        } else {
            LegacyImportStatus::Blocked
        };
        Self {
            status,
            source_evidence,
            source_version,
            root_summary,
            account,
            positions,
            companies,
            founder,
            blockers,
            warnings,
            migratable_items,
            differences,
        }
    }

    /// 返回总体预检状态。
    #[must_use]
    pub const fn status(&self) -> LegacyImportStatus {
        self.status
    }
    /// 判断预览是否被阻断。
    #[must_use]
    pub const fn is_blocked(&self) -> bool {
        matches!(self.status, LegacyImportStatus::Blocked)
    }
    /// 返回原文证据；旧键缺失时为空。
    #[must_use]
    pub fn source_evidence(&self) -> Option<&LegacySourceEvidence> {
        self.source_evidence.as_ref()
    }
    /// 返回可精确解析的源版本。
    #[must_use]
    pub const fn source_version(&self) -> Option<i32> {
        self.source_version
    }
    /// 返回通过校验的根摘要。
    #[must_use]
    pub fn root_summary(&self) -> Option<&LegacyRootSummary> {
        self.root_summary.as_ref()
    }
    /// 返回通过校验的账户摘要。
    #[must_use]
    pub fn account(&self) -> Option<&LegacyAccountSummary> {
        self.account.as_ref()
    }
    /// 返回稳定排序的净头寸。
    #[must_use]
    pub fn positions(&self) -> &[LegacyPositionSummary] {
        &self.positions
    }
    /// 返回稳定排序的公司摘要。
    #[must_use]
    pub fn companies(&self) -> &[LegacyCompanySummary] {
        &self.companies
    }
    /// 返回通过校验的创始人摘要。
    #[must_use]
    pub fn founder(&self) -> Option<&LegacyFounderSummary> {
        self.founder.as_ref()
    }
    /// 返回稳定排序的阻断项。
    #[must_use]
    pub fn blockers(&self) -> &[LegacyImportFinding] {
        &self.blockers
    }
    /// 返回稳定排序的警告项。
    #[must_use]
    pub fn warnings(&self) -> &[LegacyImportFinding] {
        &self.warnings
    }
    /// 返回稳定排序的迁移清单。
    #[must_use]
    pub fn migratable_items(&self) -> &[LegacyImportItem] {
        &self.migratable_items
    }
    /// 返回稳定排序的差异清单。
    #[must_use]
    pub fn differences(&self) -> &[LegacyDifferenceEntry] {
        &self.differences
    }
}
