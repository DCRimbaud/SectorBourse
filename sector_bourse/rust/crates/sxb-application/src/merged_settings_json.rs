//! 合并设置 JSON 的严格解析与 typed 设置提取。
//!
//! 职责：以单一 Rust 文法校验对象、数组、字符串转义、深度、重复 key 和 JSON 数字，
//! 并输出供 ABI129/ABI130/ABI127 使用的只读设置快照。
//! 边界：只处理文本到值域字段的映射，不读取文件、LunaLib、游戏 API 或持久化状态。
//! 失败语义：非严格 JSON 返回 `SXB-MERGED-SETTINGS-JSON`；campaign-start 字段类型错误
//! 单独记录，不阻断玩家设置提取。

use std::collections::BTreeMap;

/// 严格 JSON 允许的最大对象/数组递归深度。
const MAX_DEPTH: usize = 64;
/// 科学计数法指数最多允许的十进制位数。
const MAX_EXPONENT_DIGITS: usize = 6;
/// 合并设置 JSON 解析失败的稳定诊断码。
const DIAGNOSTIC_JSON: &str = "SXB-MERGED-SETTINGS-JSON";
/// campaign-start 字段类型校验失败的稳定诊断码。
const DIAGNOSTIC_CAMPAIGN_FIELD: &str = "SXB-MERGED-SETTINGS-CAMPAIGN-FIELD";

/// 合并设置 JSON 解析失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MergedSettingsJsonErrorV1;

impl MergedSettingsJsonErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        DIAGNOSTIC_JSON
    }
}

/// 市场运行时设置输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedMarketSettingsV1 {
    /// 多标的市场总开关。
    pub multi_instrument_enabled: Option<bool>,
    /// 最大市场通道数；`0` 表示无业务上限，保留全部合格公司。
    pub maximum_instrument_count: Option<i64>,
    /// 每游戏日 tick 数。
    pub ticks_per_day: Option<i64>,
    /// 单帧最多追赶 tick 数。
    pub maximum_catch_up_ticks_per_frame: Option<i64>,
    /// 每手股数。
    pub board_lot_size: Option<i64>,
}

/// 终端显示设置输入；字段缺失或类型错误均保持为 `None`。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedTerminalDisplaySettingsV1 {
    /// 大额信用点缩写开关。
    pub abbreviate_large_credit_amounts: Option<bool>,
    /// 原始涨跌配色配置值。
    pub direction_color_convention: Option<String>,
    /// 活动订单可见行数。
    pub visible_order_limit: Option<i64>,
    /// 近期成交可见行数。
    pub visible_fill_limit: Option<i64>,
    /// 市场列表可见行数。
    pub visible_market_limit: Option<i64>,
    /// 单行行业标识数。
    pub visible_industry_limit: Option<i64>,
    /// 单市场行业名称数。
    pub industry_names_per_market_limit: Option<i64>,
    /// 经济预览开关。
    pub show_economy_preview: Option<bool>,
    /// NPC 参与者归因开关。
    pub show_participant_attribution: Option<bool>,
    /// 诊断工作区可见性。
    pub show_diagnostics_workspace: Option<bool>,
    /// 原始初始工作区配置值。
    pub initial_workspace: Option<String>,
    /// UI 日志总开关。
    pub ui_logging_enabled: Option<bool>,
    /// UI 详细日志开关。
    pub ui_logging_detailed: Option<bool>,
    /// 开发者模式开关。
    pub developer_mode: Option<bool>,
    /// 减少动效开关。
    pub reduce_motion: Option<bool>,
    /// 玩家势力公司名预设色原始配置值。
    pub player_faction_color_preset: Option<String>,
}

/// 公司投影、bootstrap 与估值设置输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedCompanySettingsV1 {
    /// 是否纳入玩家拥有市场。
    pub include_player_owned: Option<bool>,
    /// 是否纳入非功能性行业。
    pub include_non_functional: Option<bool>,
    /// 是否纳入建设中的行业。
    pub include_building: Option<bool>,
    /// 是否纳入升级中的行业。
    pub include_upgrading: Option<bool>,
    /// bootstrap 股本（十亿股）。
    pub bootstrap_shares_outstanding_billions: Option<f64>,
    /// 旧版 bootstrap 股本（整股）。
    pub bootstrap_shares_outstanding_units: Option<i64>,
    /// bootstrap 市值下限（十亿信用点）。
    pub bootstrap_minimum_market_cap_billions: Option<f64>,
    /// bootstrap 市值上限（十亿信用点）。
    pub bootstrap_maximum_market_cap_billions: Option<f64>,
    /// 无 mark 时的回退价格（信用点）。
    pub bootstrap_fallback_price_credits: Option<f64>,
    /// 中文显示名覆盖。
    pub display_name_overrides_zh: Option<String>,
    /// 英文显示名覆盖。
    pub display_name_overrides_en: Option<String>,
}

/// 订单设置输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedOrderSettingsV1 {
    /// 每账户最大活跃订单玩法上限，必须为正整数。
    pub maximum_active_orders_per_account: Option<i64>,
}

/// 产品指数设置输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedProductIndexSettingsV1 {
    /// 是否启用综合指数。
    pub composite_enabled: Option<bool>,
    /// 是否启用行业指数。
    pub industry_enabled: Option<bool>,
    /// 是否启用势力只读指数。
    pub faction_read_only_enabled: Option<bool>,
    /// 最少成分公司数。
    pub minimum_group_components: Option<i64>,
    /// 行业指数数量软预算。
    pub maximum_industry_indices: Option<i64>,
    /// 势力只读指数数量软预算。
    pub maximum_faction_indices: Option<i64>,
}

/// 终端交易设置输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedTerminalTradingSettingsV1 {
    /// 默认钱包存入金额。
    pub wallet_deposit_credits: Option<i64>,
    /// 默认钱包取出金额。
    pub wallet_withdrawal_credits: Option<i64>,
    /// 主数量快捷值。
    pub primary_order_quantity: Option<i64>,
    /// 次数量快捷值。
    pub secondary_order_quantity: Option<i64>,
    /// 是否启用保证金多头票据。
    pub margin_long_enabled: Option<bool>,
    /// 是否允许建立新的借券空头。
    pub short_selling_enabled: Option<bool>,
    /// 最大杠杆倍数。
    pub maximum_leverage: Option<f64>,
    /// 默认订单有效期。
    pub default_time_in_force: Option<String>,
    /// 止损触发距离（百分点）。
    pub stop_loss_percent: Option<f64>,
    /// 止损保护距离（百分点）。
    pub stop_protection_percent: Option<f64>,
}

/// 商品合约设置输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedCommodityContractSettingsV1 {
    /// 是否开放商品现金结算合约。
    pub enabled: Option<bool>,
    /// 合约周期（游戏日）。
    pub cycle_game_days: Option<i64>,
    /// 到期前停止新开仓窗口（游戏日）。
    pub settlement_window_game_days: Option<i64>,
    /// 每张合约数量乘数。
    pub multiplier_units: Option<i64>,
}

/// 公司目录玩家名称覆盖输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedCompanyNamesSettingsV1 {
    /// 玩家民生公司名称。
    pub player_civil: Option<String>,
    /// 玩家资源公司名称。
    pub player_resources: Option<String>,
    /// 玩家工业公司名称。
    pub player_industry: Option<String>,
    /// 玩家医疗研究公司名称。
    pub player_medical_research: Option<String>,
    /// 玩家边境公司名称。
    pub player_frontier: Option<String>,
}

/// 产品范围设置输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedProductsSettingsV1 {
    /// 是否仅保留股票产品范围。
    pub stock_only_mode: Option<bool>,
}

/// 玩家设置策略输入树的 Rust 只读快照。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MergedPlayerSettingsSnapshotV1 {
    /// 终端显示设置。
    pub display: MergedTerminalDisplaySettingsV1,
    /// 市场设置。
    pub market: MergedMarketSettingsV1,
    /// 公司设置。
    pub company: MergedCompanySettingsV1,
    /// 订单设置。
    pub orders: MergedOrderSettingsV1,
    /// 产品指数设置。
    pub index: MergedProductIndexSettingsV1,
    /// 终端交易设置。
    pub trading: MergedTerminalTradingSettingsV1,
    /// 商品合约设置。
    pub contracts: MergedCommodityContractSettingsV1,
    /// 公司目录名称覆盖。
    pub company_names: MergedCompanyNamesSettingsV1,
    /// 产品范围设置。
    pub products: MergedProductsSettingsV1,
}

/// 合并设置 JSON 的完整规范化结果。
#[derive(Clone, Debug, PartialEq)]
pub struct MergedSettingsJsonSnapshotV1 {
    /// 玩家设置策略输入。
    pub settings: MergedPlayerSettingsSnapshotV1,
    /// campaign-start 严格字段校验是否通过。
    pub campaign_start_valid: bool,
    /// campaign-start 字段诊断码。
    pub campaign_start_diagnostic_code: Option<&'static str>,
    /// 钱包扩展开关字段是否存在。
    pub has_wallet_extend_credit_limit: bool,
    /// 钱包扩展开关布尔值。
    pub wallet_extend_credit_limit: bool,
}

/// 严格解析合并设置 JSON 并提取玩家设置、campaign-start 有效性与钱包开关。
pub fn parse_merged_settings_json(
    source: &str,
) -> Result<MergedSettingsJsonSnapshotV1, MergedSettingsJsonErrorV1> {
    let mut parser = StrictJsonParser::new(source);
    let value = parser.parse_document()?;
    let JsonValue::Object(root) = value else {
        return Err(MergedSettingsJsonErrorV1);
    };
    let settings = extract_player_settings(&root);
    let (campaign_start_valid, campaign_start_diagnostic_code) =
        validate_campaign_start_fields(&root);
    let (has_wallet_extend_credit_limit, wallet_extend_credit_limit) =
        extract_wallet_extend_credit_limit(&root);
    Ok(MergedSettingsJsonSnapshotV1 {
        settings,
        campaign_start_valid,
        campaign_start_diagnostic_code,
        has_wallet_extend_credit_limit,
        wallet_extend_credit_limit,
    })
}

#[derive(Clone, Debug, PartialEq)]
enum JsonValue {
    Object(BTreeMap<String, JsonValue>),
    Array(Vec<JsonValue>),
    String(String),
    Integer(i64),
    Float(f64),
    Bool(bool),
    Null,
}

impl JsonValue {
    fn as_object(&self) -> Option<&BTreeMap<String, JsonValue>> {
        match self {
            Self::Object(value) => Some(value),
            _ => None,
        }
    }
}

struct StrictJsonParser<'a> {
    source: &'a str,
    bytes: &'a [u8],
    index: usize,
    depth: usize,
}

impl<'a> StrictJsonParser<'a> {
    fn new(source: &'a str) -> Self {
        Self {
            source,
            bytes: source.as_bytes(),
            index: 0,
            depth: 0,
        }
    }

    fn parse_document(&mut self) -> Result<JsonValue, MergedSettingsJsonErrorV1> {
        self.skip_whitespace();
        let value = self.parse_value()?;
        self.skip_whitespace();
        if self.index != self.bytes.len() {
            return Err(MergedSettingsJsonErrorV1);
        }
        Ok(value)
    }

    fn parse_value(&mut self) -> Result<JsonValue, MergedSettingsJsonErrorV1> {
        self.skip_whitespace();
        let Some(&current) = self.bytes.get(self.index) else {
            return Err(MergedSettingsJsonErrorV1);
        };
        match current {
            b'{' => self.parse_object(),
            b'[' => self.parse_array(),
            b'"' => self.parse_string().map(JsonValue::String),
            b't' => {
                self.parse_literal(b"true")?;
                Ok(JsonValue::Bool(true))
            }
            b'f' => {
                self.parse_literal(b"false")?;
                Ok(JsonValue::Bool(false))
            }
            b'n' => {
                self.parse_literal(b"null")?;
                Ok(JsonValue::Null)
            }
            b'-' | b'0'..=b'9' => self.parse_number(),
            _ => Err(MergedSettingsJsonErrorV1),
        }
    }

    fn parse_object(&mut self) -> Result<JsonValue, MergedSettingsJsonErrorV1> {
        self.enter_depth()?;
        self.advance(1);
        self.skip_whitespace();
        let mut result = BTreeMap::new();
        if self.consume(b'}') {
            self.leave_depth();
            return Ok(JsonValue::Object(result));
        }
        loop {
            self.skip_whitespace();
            if self.bytes.get(self.index) != Some(&b'"') {
                return Err(MergedSettingsJsonErrorV1);
            }
            let key = self.parse_string()?;
            self.skip_whitespace();
            if !self.consume(b':') {
                return Err(MergedSettingsJsonErrorV1);
            }
            let value = self.parse_value()?;
            if result.insert(key, value).is_some() {
                return Err(MergedSettingsJsonErrorV1);
            }
            self.skip_whitespace();
            if self.consume(b'}') {
                self.leave_depth();
                return Ok(JsonValue::Object(result));
            }
            if !self.consume(b',') {
                return Err(MergedSettingsJsonErrorV1);
            }
        }
    }

    fn parse_array(&mut self) -> Result<JsonValue, MergedSettingsJsonErrorV1> {
        self.enter_depth()?;
        self.advance(1);
        self.skip_whitespace();
        let mut result = Vec::new();
        if self.consume(b']') {
            self.leave_depth();
            return Ok(JsonValue::Array(result));
        }
        loop {
            result.push(self.parse_value()?);
            self.skip_whitespace();
            if self.consume(b']') {
                self.leave_depth();
                return Ok(JsonValue::Array(result));
            }
            if !self.consume(b',') {
                return Err(MergedSettingsJsonErrorV1);
            }
        }
    }

    fn parse_string(&mut self) -> Result<String, MergedSettingsJsonErrorV1> {
        if !self.consume(b'"') {
            return Err(MergedSettingsJsonErrorV1);
        }
        let mut result = String::new();
        while self.index < self.bytes.len() {
            let byte = self.bytes[self.index];
            if byte == b'"' {
                self.advance(1);
                return Ok(result);
            }
            if byte == b'\\' {
                self.advance(1);
                self.parse_escape_into(&mut result)?;
                continue;
            }
            if byte < 0x20 {
                return Err(MergedSettingsJsonErrorV1);
            }
            let character = self.source[self.index..]
                .chars()
                .next()
                .ok_or(MergedSettingsJsonErrorV1)?;
            result.push(character);
            self.advance(character.len_utf8());
        }
        Err(MergedSettingsJsonErrorV1)
    }

    fn parse_escape_into(&mut self, output: &mut String) -> Result<(), MergedSettingsJsonErrorV1> {
        let escaped = *self
            .bytes
            .get(self.index)
            .ok_or(MergedSettingsJsonErrorV1)?;
        self.advance(1);
        match escaped {
            b'"' => output.push('"'),
            b'\\' => output.push('\\'),
            b'/' => output.push('/'),
            b'b' => output.push('\u{0008}'),
            b'f' => output.push('\u{000c}'),
            b'n' => output.push('\n'),
            b'r' => output.push('\r'),
            b't' => output.push('\t'),
            b'u' => {
                let first = self.parse_hex_code_unit()?;
                if (0xD800..=0xDBFF).contains(&first) {
                    if self.bytes.get(self.index) != Some(&b'\\')
                        || self.bytes.get(self.index.saturating_add(1)) != Some(&b'u')
                    {
                        return Err(MergedSettingsJsonErrorV1);
                    }
                    self.advance(2);
                    let second = self.parse_hex_code_unit()?;
                    if !(0xDC00..=0xDFFF).contains(&second) {
                        return Err(MergedSettingsJsonErrorV1);
                    }
                    let high = u32::from(first).saturating_sub(0xD800);
                    let low = u32::from(second).saturating_sub(0xDC00);
                    let scalar = 0x10000_u32
                        .checked_add(high << 10)
                        .and_then(|value| value.checked_add(low))
                        .ok_or(MergedSettingsJsonErrorV1)?;
                    output.push(char::from_u32(scalar).ok_or(MergedSettingsJsonErrorV1)?);
                } else if (0xDC00..=0xDFFF).contains(&first) {
                    return Err(MergedSettingsJsonErrorV1);
                } else {
                    output.push(char::from_u32(u32::from(first)).ok_or(MergedSettingsJsonErrorV1)?);
                }
            }
            _ => return Err(MergedSettingsJsonErrorV1),
        }
        Ok(())
    }

    fn parse_hex_code_unit(&mut self) -> Result<u16, MergedSettingsJsonErrorV1> {
        if self.bytes.len().saturating_sub(self.index) < 4 {
            return Err(MergedSettingsJsonErrorV1);
        }
        let mut value = 0u16;
        for _ in 0..4 {
            let digit = match self.bytes[self.index] {
                byte @ b'0'..=b'9' => u16::from(byte.saturating_sub(b'0')),
                byte @ b'a'..=b'f' => u16::from(byte.saturating_sub(b'a')).saturating_add(10),
                byte @ b'A'..=b'F' => u16::from(byte.saturating_sub(b'A')).saturating_add(10),
                _ => return Err(MergedSettingsJsonErrorV1),
            };
            self.advance(1);
            value = (value << 4) | digit;
        }
        Ok(value)
    }

    fn parse_number(&mut self) -> Result<JsonValue, MergedSettingsJsonErrorV1> {
        let start = self.index;
        if self.consume(b'-') && self.index >= self.bytes.len() {
            return Err(MergedSettingsJsonErrorV1);
        }
        match self.bytes.get(self.index).copied() {
            Some(b'0') => {
                self.advance(1);
                if self
                    .bytes
                    .get(self.index)
                    .is_some_and(|byte| byte.is_ascii_digit())
                {
                    return Err(MergedSettingsJsonErrorV1);
                }
            }
            Some(b'1'..=b'9') => {
                self.advance(1);
                while self
                    .bytes
                    .get(self.index)
                    .is_some_and(|byte| byte.is_ascii_digit())
                {
                    self.advance(1);
                }
            }
            _ => return Err(MergedSettingsJsonErrorV1),
        }
        let mut is_float = false;
        if self.consume(b'.') {
            is_float = true;
            let fraction_start = self.index;
            while self
                .bytes
                .get(self.index)
                .is_some_and(|byte| byte.is_ascii_digit())
            {
                self.advance(1);
            }
            if self.index == fraction_start {
                return Err(MergedSettingsJsonErrorV1);
            }
        }
        if matches!(self.bytes.get(self.index).copied(), Some(b'e' | b'E')) {
            is_float = true;
            self.advance(1);
            if matches!(self.bytes.get(self.index).copied(), Some(b'+' | b'-')) {
                self.advance(1);
            }
            let exponent_start = self.index;
            while self
                .bytes
                .get(self.index)
                .is_some_and(|byte| byte.is_ascii_digit())
            {
                self.advance(1);
            }
            let exponent_length = self.index.saturating_sub(exponent_start);
            if exponent_length == 0 || exponent_length > MAX_EXPONENT_DIGITS {
                return Err(MergedSettingsJsonErrorV1);
            }
        }
        let text = &self.source[start..self.index];
        if is_float {
            let value = text.parse::<f64>().map_err(|_| MergedSettingsJsonErrorV1)?;
            if !value.is_finite() {
                return Err(MergedSettingsJsonErrorV1);
            }
            Ok(JsonValue::Float(value))
        } else {
            let value = text.parse::<i64>().map_err(|_| MergedSettingsJsonErrorV1)?;
            Ok(JsonValue::Integer(value))
        }
    }

    fn parse_literal(&mut self, literal: &[u8]) -> Result<(), MergedSettingsJsonErrorV1> {
        if self
            .bytes
            .get(self.index..self.index.saturating_add(literal.len()))
            != Some(literal)
        {
            return Err(MergedSettingsJsonErrorV1);
        }
        self.advance(literal.len());
        Ok(())
    }

    fn enter_depth(&mut self) -> Result<(), MergedSettingsJsonErrorV1> {
        self.depth = self.depth.saturating_add(1);
        if self.depth > MAX_DEPTH {
            return Err(MergedSettingsJsonErrorV1);
        }
        Ok(())
    }

    fn leave_depth(&mut self) {
        self.depth = self.depth.saturating_sub(1);
    }

    fn advance(&mut self, count: usize) {
        self.index = self.index.saturating_add(count);
    }

    fn consume(&mut self, expected: u8) -> bool {
        if self.bytes.get(self.index) == Some(&expected) {
            self.advance(1);
            true
        } else {
            false
        }
    }

    fn skip_whitespace(&mut self) {
        while matches!(
            self.bytes.get(self.index).copied(),
            Some(b' ' | b'\n' | b'\r' | b'\t')
        ) {
            self.advance(1);
        }
    }
}

fn section<'a>(
    root: &'a BTreeMap<String, JsonValue>,
    name: &str,
) -> Option<&'a BTreeMap<String, JsonValue>> {
    match root.get(name) {
        Some(JsonValue::Object(value)) => Some(value),
        _ => Some(root),
    }
}

fn object_section<'a>(
    root: &'a BTreeMap<String, JsonValue>,
    name: &str,
) -> Option<&'a BTreeMap<String, JsonValue>> {
    root.get(name).and_then(JsonValue::as_object)
}

fn boolean_value(source: Option<&BTreeMap<String, JsonValue>>, key: &str) -> Option<bool> {
    let value = source?.get(key)?;
    match value {
        JsonValue::Bool(value) => Some(*value),
        JsonValue::String(value) if value.eq_ignore_ascii_case("true") => Some(true),
        JsonValue::String(value) if value.eq_ignore_ascii_case("false") => Some(false),
        _ => None,
    }
}

fn integer_value(source: Option<&BTreeMap<String, JsonValue>>, key: &str) -> Option<i64> {
    match source?.get(key)? {
        JsonValue::Integer(value) => Some(*value),
        JsonValue::Float(value) if value.is_finite() => Some(*value as i64),
        _ => None,
    }
}

fn double_value(source: Option<&BTreeMap<String, JsonValue>>, key: &str) -> Option<f64> {
    match source?.get(key)? {
        JsonValue::Integer(value) => Some(*value as f64),
        JsonValue::Float(value) if value.is_finite() => Some(*value),
        _ => None,
    }
}

fn text_value(source: Option<&BTreeMap<String, JsonValue>>, key: &str) -> Option<String> {
    match source?.get(key)? {
        JsonValue::String(value) => Some(value.clone()),
        JsonValue::Integer(value) => Some(value.to_string()),
        JsonValue::Float(value) if value.is_finite() => Some(format_number_text(*value)),
        JsonValue::Bool(value) => Some(if *value { "true" } else { "false" }.to_owned()),
        _ => None,
    }
}

/// 将有限浮点数转为稳定文本，整数值保留小数标记。
fn format_number_text(value: f64) -> String {
    let rendered = format!("{value}");
    if rendered.contains('.') || rendered.contains('e') || rendered.contains('E') {
        rendered
    } else {
        format!("{rendered}.0")
    }
}

fn extract_player_settings(root: &BTreeMap<String, JsonValue>) -> MergedPlayerSettingsSnapshotV1 {
    let display = section(root, "display");
    let market = section(root, "market");
    let company = section(root, "company");
    let orders = section(root, "orders");
    let index = section(root, "index");
    let trading = section(root, "trading");
    let contracts = section(root, "contracts");
    let company_names = object_section(root, "companyNames");
    let products = section(root, "products");
    MergedPlayerSettingsSnapshotV1 {
        display: MergedTerminalDisplaySettingsV1 {
            abbreviate_large_credit_amounts: boolean_value(display, "abbreviateLargeCreditAmounts"),
            direction_color_convention: text_value(display, "directionColorConvention"),
            visible_order_limit: integer_value(display, "visibleOrderLimit"),
            visible_fill_limit: integer_value(display, "visibleFillLimit"),
            visible_market_limit: integer_value(display, "visibleMarketLimit"),
            visible_industry_limit: integer_value(display, "visibleIndustryLimit"),
            industry_names_per_market_limit: integer_value(display, "industryNamesPerMarketLimit"),
            show_economy_preview: boolean_value(display, "showEconomyPreview"),
            show_participant_attribution: boolean_value(display, "showParticipantAttribution"),
            show_diagnostics_workspace: boolean_value(display, "showDiagnosticsWorkspace"),
            initial_workspace: text_value(display, "initialWorkspace"),
            ui_logging_enabled: boolean_value(display, "uiLoggingEnabled"),
            ui_logging_detailed: boolean_value(display, "uiLoggingDetailed"),
            developer_mode: boolean_value(display, "developerMode"),
            reduce_motion: boolean_value(display, "reduceMotion"),
            player_faction_color_preset: text_value(display, "playerFactionColorPreset"),
        },
        market: MergedMarketSettingsV1 {
            multi_instrument_enabled: boolean_value(market, "multiInstrumentEnabled"),
            maximum_instrument_count: integer_value(market, "maximumInstrumentCount"),
            ticks_per_day: integer_value(market, "ticksPerDay"),
            maximum_catch_up_ticks_per_frame: integer_value(market, "maximumCatchUpTicksPerFrame"),
            board_lot_size: integer_value(market, "boardLotSize"),
        },
        company: MergedCompanySettingsV1 {
            include_player_owned: boolean_value(company, "includePlayerOwned"),
            include_non_functional: boolean_value(company, "includeNonFunctional"),
            include_building: boolean_value(company, "includeBuilding"),
            include_upgrading: boolean_value(company, "includeUpgrading"),
            bootstrap_shares_outstanding_billions: double_value(
                company,
                "bootstrapSharesOutstandingBillions",
            ),
            bootstrap_shares_outstanding_units: integer_value(
                company,
                "bootstrapSharesOutstanding",
            ),
            bootstrap_minimum_market_cap_billions: double_value(
                company,
                "bootstrapMinimumMarketCapBillions",
            ),
            bootstrap_maximum_market_cap_billions: double_value(
                company,
                "bootstrapMaximumMarketCapBillions",
            ),
            bootstrap_fallback_price_credits: double_value(
                company,
                "bootstrapFallbackPriceCredits",
            ),
            display_name_overrides_zh: text_value(company, "displayNameOverridesZh"),
            display_name_overrides_en: text_value(company, "displayNameOverridesEn"),
        },
        orders: MergedOrderSettingsV1 {
            maximum_active_orders_per_account: integer_value(
                orders,
                "maximumActiveOrdersPerAccount",
            ),
        },
        index: MergedProductIndexSettingsV1 {
            composite_enabled: boolean_value(index, "compositeEnabled"),
            industry_enabled: boolean_value(index, "industryEnabled"),
            faction_read_only_enabled: boolean_value(index, "factionReadOnlyEnabled"),
            minimum_group_components: integer_value(index, "minimumGroupComponents"),
            maximum_industry_indices: integer_value(index, "maximumIndustryIndices"),
            maximum_faction_indices: integer_value(index, "maximumFactionIndices"),
        },
        trading: MergedTerminalTradingSettingsV1 {
            wallet_deposit_credits: integer_value(trading, "walletDepositCredits"),
            wallet_withdrawal_credits: integer_value(trading, "walletWithdrawalCredits"),
            primary_order_quantity: integer_value(trading, "primaryOrderQuantity"),
            secondary_order_quantity: integer_value(trading, "secondaryOrderQuantity"),
            margin_long_enabled: boolean_value(trading, "marginLongEnabled"),
            short_selling_enabled: boolean_value(trading, "shortSellingEnabled"),
            maximum_leverage: double_value(trading, "maximumLeverage"),
            default_time_in_force: text_value(trading, "defaultTimeInForce"),
            stop_loss_percent: double_value(trading, "stopLossPercent"),
            stop_protection_percent: double_value(trading, "stopProtectionPercent"),
        },
        contracts: MergedCommodityContractSettingsV1 {
            enabled: boolean_value(contracts, "commodityContractsEnabled"),
            cycle_game_days: integer_value(contracts, "commodityContractCycleGameDays"),
            settlement_window_game_days: integer_value(
                contracts,
                "commodityContractSettlementWindowGameDays",
            ),
            multiplier_units: integer_value(contracts, "commodityContractMultiplierUnits"),
        },
        company_names: MergedCompanyNamesSettingsV1 {
            player_civil: text_value(company_names, "playerCivil"),
            player_resources: text_value(company_names, "playerResources"),
            player_industry: text_value(company_names, "playerIndustry"),
            player_medical_research: text_value(company_names, "playerMedicalResearch"),
            player_frontier: text_value(company_names, "playerFrontier"),
        },
        products: MergedProductsSettingsV1 {
            stock_only_mode: boolean_value(products, "stockOnlyMode"),
        },
    }
}

fn validate_campaign_start_fields(
    root: &BTreeMap<String, JsonValue>,
) -> (bool, Option<&'static str>) {
    if !validate_section(
        root,
        "market",
        &[
            CampaignField::Bool("multiInstrumentEnabled"),
            CampaignField::Integer("maximumInstrumentCount"),
            CampaignField::Integer("ticksPerDay"),
            CampaignField::Integer("maximumCatchUpTicksPerFrame"),
            CampaignField::Integer("boardLotSize"),
        ],
    ) {
        return (false, Some(DIAGNOSTIC_CAMPAIGN_FIELD));
    }
    if !validate_section(
        root,
        "company",
        &[
            CampaignField::Bool("includePlayerOwned"),
            CampaignField::Bool("includeNonFunctional"),
            CampaignField::Bool("includeBuilding"),
            CampaignField::Bool("includeUpgrading"),
            CampaignField::Double("bootstrapSharesOutstandingBillions"),
            CampaignField::Integer("bootstrapSharesOutstanding"),
            CampaignField::Double("bootstrapMinimumMarketCapBillions"),
            CampaignField::Double("bootstrapMaximumMarketCapBillions"),
            CampaignField::Double("bootstrapFallbackPriceCredits"),
        ],
    ) {
        return (false, Some(DIAGNOSTIC_CAMPAIGN_FIELD));
    }
    (true, None)
}

enum CampaignField {
    Bool(&'static str),
    Integer(&'static str),
    Double(&'static str),
}

fn validate_section(
    root: &BTreeMap<String, JsonValue>,
    name: &str,
    fields: &[CampaignField],
) -> bool {
    let Some(value) = root.get(name) else {
        return true;
    };
    let JsonValue::Object(section) = value else {
        return false;
    };
    fields.iter().all(|field| match field {
        CampaignField::Bool(key) => {
            matches!(section.get(*key), None | Some(JsonValue::Bool(_)))
        }
        CampaignField::Integer(key) => {
            matches!(section.get(*key), None | Some(JsonValue::Integer(_)))
        }
        CampaignField::Double(key) => {
            matches!(
                section.get(*key),
                None | Some(JsonValue::Integer(_) | JsonValue::Float(_))
            )
        }
    })
}

fn extract_wallet_extend_credit_limit(root: &BTreeMap<String, JsonValue>) -> (bool, bool) {
    let source = match root.get("wallet") {
        Some(JsonValue::Object(wallet)) => wallet,
        _ => root,
    };
    match source.get("extendCreditLimitTo64Bit") {
        Some(JsonValue::Bool(value)) => (true, *value),
        _ => (false, false),
    }
}

#[cfg(test)]
mod tests {
    use super::{parse_merged_settings_json, MergedSettingsJsonErrorV1};

    #[test]
    fn parses_current_settings_json_with_decimals_and_wallet_flag() {
        let source = r#"{
            "schemaVersion": 16,
            "wallet": {"extendCreditLimitTo64Bit": true},
            "display": {"playerFactionColorPreset": "green", "abbreviateLargeCreditAmounts": true},
            "market": {"multiInstrumentEnabled": true, "maximumInstrumentCount": 100, "boardLotSize": 100},
            "products": {"stockOnlyMode": true},
            "company": {
                "includePlayerOwned": true,
                "bootstrapSharesOutstandingBillions": 0.01,
                "bootstrapMinimumMarketCapBillions": 6.3,
                "bootstrapMaximumMarketCapBillions": 20.0,
                "bootstrapFallbackPriceCredits": 1000.0,
                "displayNameOverridesZh": "苍穹"
            },
            "trading": {"maximumLeverage": 2.0, "defaultTimeInForce": "GTC", "stopLossPercent": 5.0},
            "companyNames": {"playerCivil": "天穹民生"},
            "orders": {"maximumActiveOrdersPerAccount": 20}
        }"#;
        let parsed = parse_merged_settings_json(source).expect("settings");
        assert!(parsed.campaign_start_valid);
        assert!(parsed.has_wallet_extend_credit_limit);
        assert!(parsed.wallet_extend_credit_limit);
        assert_eq!(
            parsed
                .settings
                .display
                .player_faction_color_preset
                .as_deref(),
            Some("green")
        );
        assert_eq!(parsed.settings.market.maximum_instrument_count, Some(100));
        assert_eq!(
            parsed
                .settings
                .company
                .bootstrap_shares_outstanding_billions,
            Some(0.01)
        );
        assert_eq!(parsed.settings.trading.maximum_leverage, Some(2.0));
        assert_eq!(
            parsed.settings.company_names.player_civil.as_deref(),
            Some("天穹民生")
        );
    }

    #[test]
    fn player_settings_are_lenient_while_campaign_start_is_strict() {
        let parsed = parse_merged_settings_json(
            r#"{"market":{"ticksPerDay":"4","boardLotSize":100.0},"company":{"includePlayerOwned":"true"}}"#,
        )
        .expect("settings");
        assert_eq!(parsed.settings.market.board_lot_size, Some(100));
        assert_eq!(parsed.settings.market.ticks_per_day, None);
        assert_eq!(parsed.settings.company.include_player_owned, Some(true));
        assert!(!parsed.campaign_start_valid);
        assert_eq!(
            parsed.campaign_start_diagnostic_code,
            Some("SXB-MERGED-SETTINGS-CAMPAIGN-FIELD")
        );
    }

    #[test]
    fn rejects_duplicate_keys_bad_numbers_bad_surrogates_and_excess_depth() {
        assert_eq!(
            parse_merged_settings_json(r#"{"field":1,"field":2}"#),
            Err(MergedSettingsJsonErrorV1)
        );
        assert_eq!(
            parse_merged_settings_json(r#"{"field":9223372036854775808}"#),
            Err(MergedSettingsJsonErrorV1)
        );
        assert_eq!(
            parse_merged_settings_json(r#"{"field":1.}"#),
            Err(MergedSettingsJsonErrorV1)
        );
        assert_eq!(
            parse_merged_settings_json(r#"{"field":"\uD83D"}"#),
            Err(MergedSettingsJsonErrorV1)
        );
        assert_eq!(
            parse_merged_settings_json(r#"{"field":"\uDE80"}"#),
            Err(MergedSettingsJsonErrorV1)
        );
        let mut deep = String::from("{\"a\":");
        for _ in 0..65 {
            deep.push('[');
        }
        deep.push_str("0");
        for _ in 0..65 {
            deep.push(']');
        }
        deep.push('}');
        assert_eq!(
            parse_merged_settings_json(&deep),
            Err(MergedSettingsJsonErrorV1)
        );
    }

    #[test]
    fn parses_unicode_escapes_and_rejects_non_ascii_hex() {
        let parsed = parse_merged_settings_json(
            r#"{"companyNames":{"playerCivil":"\u5929\u7a79"},"company":{"displayNameOverridesZh":"\uD83D\uDE80"}}"#,
        )
        .expect("settings");
        assert_eq!(
            parsed.settings.company_names.player_civil.as_deref(),
            Some("天穹")
        );
        assert_eq!(
            parsed.settings.company.display_name_overrides_zh.as_deref(),
            Some("\u{1F680}")
        );
        assert_eq!(
            parse_merged_settings_json(r#"{"companyNames":{"playerCivil":"\u１２３４"}}"#),
            Err(MergedSettingsJsonErrorV1)
        );
    }
}
