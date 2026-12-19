//! 基金定义、窗口策略、官方 NAV 与终止值。
//!
//! 本模块只接受外部认证事实。指数基金 NAV 必须携带综合指数认证收盘来源，
//! 货币基金 NAV 必须携带已认证的货币基金估值来源，终止 NAV 必须携带终止中位数来源；
//! 本模块不会根据指数、基础价格、目标曲线或随机噪声自行生成 NAV。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use serde::{Deserialize, Serialize};
use sxb_canonical::CanonicalWriter;
use sxb_math::mul_div_ceiling;
use sxb_types::{Money, Price};

use crate::{FundError, FundErrorCodeV1};

/// 当前基金状态和事件书 schema。
pub const FUND_SCHEMA_VERSION: u32 = 1;
/// Stage 5 唯一综合指数基金稳定身份。
pub const COMPOSITE_INDEX_FUND_ID: &str = "fund-composite-index-v1";
/// Stage 5 唯一货币基金稳定身份。
pub const MONEY_MARKET_FUND_ID: &str = "fund-money-market-v1";

pub(crate) const HASH_HEX_LENGTH: usize = 64;
pub(crate) const ZERO_HASH: &str =
    "0000000000000000000000000000000000000000000000000000000000000000";
pub(crate) const FEE_PPM_DENOMINATOR: i64 = 1_000_000;
const MAX_TEXT_LENGTH: usize = 160;

/// 基金类型。
///
/// Stage 5 只创建 `CompositeIndex` 和 `MoneyMarket` 各一个产品实例；未来新增类型必须
/// 提升 schema，并另行冻结 NAV 来源、额度和终止语义。
#[derive(Clone, Copy, Debug, Deserialize, Eq, Hash, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum FundKindV1 {
    /// 跟踪综合指数的现金申赎基金。
    CompositeIndex,
    /// 低波动货币基金。
    MoneyMarket,
}

impl FundKindV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::CompositeIndex => "COMPOSITE_INDEX",
            Self::MoneyMarket => "MONEY_MARKET",
        }
    }
}

/// 基金底层引用。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum FundUnderlyingV1 {
    /// 综合指数身份。
    CompositeIndex {
        /// 已发布综合指数的稳定身份。
        index_id: String,
    },
    /// 货币基金估值策略身份。
    MoneyMarket {
        /// 货币基金估值策略的稳定身份。
        policy_id: String,
    },
}

impl FundUnderlyingV1 {
    /// 返回底层引用身份。
    #[must_use]
    pub fn reference_id(&self) -> &str {
        match self {
            Self::CompositeIndex { index_id } => index_id,
            Self::MoneyMarket { policy_id } => policy_id,
        }
    }

    fn persisted_kind(&self) -> &'static str {
        match self {
            Self::CompositeIndex { .. } => "COMPOSITE_INDEX",
            Self::MoneyMarket { .. } => "MONEY_MARKET",
        }
    }
}

/// 基金费率策略。
///
/// 管理费以每日百万分率保存，只作为已认证净值形成的审计元数据；官方 NAV 已被视为
/// 扣除管理费后的净值。申赎订单只计算各自的申赎费，避免再次扣管理费。所有费用使用
/// 最小货币单位向上取整，费用不足一分时也不允许向下抹零。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundFeePolicyV1 {
    management_fee_ppm_per_day: i64,
    subscription_fee_ppm: i64,
    redemption_fee_ppm: i64,
}

impl FundFeePolicyV1 {
    /// 创建已校验费率策略。
    pub fn new(
        management_fee_ppm_per_day: i64,
        subscription_fee_ppm: i64,
        redemption_fee_ppm: i64,
    ) -> Result<Self, FundError> {
        if !(0..=FEE_PPM_DENOMINATOR).contains(&management_fee_ppm_per_day)
            || !(0..FEE_PPM_DENOMINATOR).contains(&subscription_fee_ppm)
            || !(0..FEE_PPM_DENOMINATOR).contains(&redemption_fee_ppm)
        {
            return Err(invalid_policy(
                "feePolicy",
                "fee PPM values must be within 0..=1,000,000",
            ));
        }
        Ok(Self {
            management_fee_ppm_per_day,
            subscription_fee_ppm,
            redemption_fee_ppm,
        })
    }

    /// 返回每日管理费百万分率；该费用由认证 NAV 来源负责，不在订单中重复收取。
    #[must_use]
    pub const fn management_fee_ppm_per_day(self) -> i64 {
        self.management_fee_ppm_per_day
    }

    /// 返回申购费百万分率。
    #[must_use]
    pub const fn subscription_fee_ppm(self) -> i64 {
        self.subscription_fee_ppm
    }

    /// 返回赎回费百万分率。
    #[must_use]
    pub const fn redemption_fee_ppm(self) -> i64 {
        self.redemption_fee_ppm
    }

    pub(crate) fn subscription_fee(self, gross: Money) -> Result<Money, FundError> {
        fee_amount(gross, self.subscription_fee_ppm, "subscriptionFee")
    }

    pub(crate) fn redemption_fee(self, gross: Money) -> Result<Money, FundError> {
        fee_amount(gross, self.redemption_fee_ppm, "redemptionFee")
    }

    fn write_canonical(self, writer: &mut CanonicalWriter) -> Result<(), FundError> {
        hash_long(
            writer,
            "managementFeePpmPerDay",
            self.management_fee_ppm_per_day,
        )?;
        hash_long(writer, "subscriptionFeePpm", self.subscription_fee_ppm)?;
        hash_long(writer, "redemptionFeePpm", self.redemption_fee_ppm)
    }
}

/// 基金申赎窗口与到账延迟策略。
///
/// 每个窗口从绝对 tick 零点开始，`submissionCutoffOffsetTicks` 是窗口内最后可进入
/// 本次 NAV 截止的 tick。截止后提交的请求进入下一窗口，不回填旧 NAV。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundCalendarPolicyV1 {
    ticks_per_day: i64,
    window_interval_ticks: i64,
    submission_cutoff_offset_ticks: i64,
    confirmation_delay_ticks: i64,
    settlement_delay_ticks: i64,
}

impl FundCalendarPolicyV1 {
    /// 创建已校验窗口策略。
    pub fn new(
        ticks_per_day: i64,
        window_interval_ticks: i64,
        submission_cutoff_offset_ticks: i64,
        confirmation_delay_ticks: i64,
        settlement_delay_ticks: i64,
    ) -> Result<Self, FundError> {
        if ticks_per_day <= 0
            || window_interval_ticks <= 0
            || submission_cutoff_offset_ticks < 0
            || submission_cutoff_offset_ticks >= window_interval_ticks
            || confirmation_delay_ticks < 0
            || settlement_delay_ticks < 0
        {
            return Err(invalid_policy(
                "calendarPolicy",
                "calendar ticks and delays are outside the supported relation",
            ));
        }
        let _ = checked_add(
            submission_cutoff_offset_ticks,
            confirmation_delay_ticks,
            "calendarPolicy.confirmationTick",
        )?;
        let _ = checked_add(
            checked_add(
                submission_cutoff_offset_ticks,
                confirmation_delay_ticks,
                "calendarPolicy.confirmationTick",
            )?,
            settlement_delay_ticks,
            "calendarPolicy.settlementTick",
        )?;
        Ok(Self {
            ticks_per_day,
            window_interval_ticks,
            submission_cutoff_offset_ticks,
            confirmation_delay_ticks,
            settlement_delay_ticks,
        })
    }

    /// 返回 Stage 5 当前冻结的示例窗口：每日 2 tick、七天一周、截止点为窗口第 10 tick。
    ///
    /// 该值不是产品强制常量；运行时可以从玩家配置创建不同策略，但确认后的状态必须保持原策略。
    pub fn stage5_default() -> Result<Self, FundError> {
        Self::new(2, 14, 10, 2, 2)
    }

    /// 返回每日 tick 数。
    #[must_use]
    pub const fn ticks_per_day(self) -> i64 {
        self.ticks_per_day
    }

    /// 返回窗口总 tick 数。
    #[must_use]
    pub const fn window_interval_ticks(self) -> i64 {
        self.window_interval_ticks
    }

    /// 返回窗口内提交截止偏移。
    #[must_use]
    pub const fn submission_cutoff_offset_ticks(self) -> i64 {
        self.submission_cutoff_offset_ticks
    }

    /// 返回 NAV 截止到确认处理的最小延迟。
    #[must_use]
    pub const fn confirmation_delay_ticks(self) -> i64 {
        self.confirmation_delay_ticks
    }

    /// 返回确认到资金/份额可结算的最小延迟。
    #[must_use]
    pub const fn settlement_delay_ticks(self) -> i64 {
        self.settlement_delay_ticks
    }

    /// 计算 tick 所属游戏日。
    pub fn game_day(self, tick: i64) -> Result<u64, FundError> {
        require_non_negative_tick(tick, "tick")?;
        u64::try_from(
            tick.checked_div(self.ticks_per_day)
                .ok_or_else(|| arithmetic("calendarPolicy.ticksPerDay"))?,
        )
        .map_err(|_| arithmetic("calendarPolicy.gameDay"))
    }

    /// 为提交 tick 选择本次或下一窗口。
    pub fn window_for_submission(self, tick: i64) -> Result<FundWindowScheduleV1, FundError> {
        require_non_negative_tick(tick, "submissionTick")?;
        let interval = self.window_interval_ticks;
        let window_start = tick
            .checked_div(interval)
            .and_then(|value| value.checked_mul(interval))
            .ok_or_else(|| arithmetic("calendarPolicy.windowStart"))?;
        let current_cutoff = checked_add(
            window_start,
            self.submission_cutoff_offset_ticks,
            "calendarPolicy.currentCutoff",
        )?;
        if tick <= current_cutoff {
            self.schedule_for_cutoff(current_cutoff)
        } else {
            let next_start = checked_add(window_start, interval, "calendarPolicy.nextWindowStart")?;
            let next_cutoff = checked_add(
                next_start,
                self.submission_cutoff_offset_ticks,
                "calendarPolicy.nextCutoff",
            )?;
            self.schedule_for_cutoff(next_cutoff)
        }
    }

    /// 为已经选定的 NAV 截止 tick 生成确认和结算时刻。
    pub fn schedule_for_cutoff(self, cutoff_tick: i64) -> Result<FundWindowScheduleV1, FundError> {
        require_non_negative_tick(cutoff_tick, "navCutoffTick")?;
        let window_start = cutoff_tick
            .checked_sub(self.submission_cutoff_offset_ticks)
            .ok_or_else(|| arithmetic("calendarPolicy.windowStart"))?;
        if window_start.rem_euclid(self.window_interval_ticks) != 0 {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "navCutoffTick",
                "NAV cutoff is not aligned to the fund calendar",
            ));
        }
        let confirmation_tick = checked_add(
            cutoff_tick,
            self.confirmation_delay_ticks,
            "calendarPolicy.confirmationTick",
        )?;
        let settlement_tick = checked_add(
            confirmation_tick,
            self.settlement_delay_ticks,
            "calendarPolicy.settlementTick",
        )?;
        Ok(FundWindowScheduleV1 {
            cutoff_tick,
            confirmation_tick,
            settlement_tick,
            quota_day: self.game_day(cutoff_tick)?,
        })
    }

    /// 返回当前截止窗口之后的下一个窗口。
    pub fn next_window_after(self, cutoff_tick: i64) -> Result<FundWindowScheduleV1, FundError> {
        let current = self.schedule_for_cutoff(cutoff_tick)?;
        let window_start = checked_add(
            current
                .cutoff_tick
                .checked_sub(self.submission_cutoff_offset_ticks)
                .ok_or_else(|| arithmetic("calendarPolicy.windowStart"))?,
            self.window_interval_ticks,
            "calendarPolicy.nextWindowStart",
        )?;
        let next_cutoff = checked_add(
            window_start,
            self.submission_cutoff_offset_ticks,
            "calendarPolicy.nextCutoff",
        )?;
        self.schedule_for_cutoff(next_cutoff)
    }

    pub(crate) fn write_canonical(self, writer: &mut CanonicalWriter) -> Result<(), FundError> {
        hash_long(writer, "ticksPerDay", self.ticks_per_day)?;
        hash_long(writer, "windowIntervalTicks", self.window_interval_ticks)?;
        hash_long(
            writer,
            "submissionCutoffOffsetTicks",
            self.submission_cutoff_offset_ticks,
        )?;
        hash_long(
            writer,
            "confirmationDelayTicks",
            self.confirmation_delay_ticks,
        )?;
        hash_long(writer, "settlementDelayTicks", self.settlement_delay_ticks)
    }
}

/// 基金每日额度策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundQuotaPolicyV1 {
    #[serde(serialize_with = "serialize_money")]
    daily_subscription_amount: Money,
    daily_redemption_units: i64,
}

impl FundQuotaPolicyV1 {
    /// 创建已校验日额度策略。
    pub fn new(
        daily_subscription_amount: Money,
        daily_redemption_units: i64,
    ) -> Result<Self, FundError> {
        if daily_subscription_amount.minor_units() <= 0
            || daily_redemption_units <= 0
            || daily_redemption_units > sxb_types::MAX_QUANTITY_UNITS
        {
            return Err(invalid_policy(
                "quotaPolicy",
                "daily quotas must be positive and within the quantity limit",
            ));
        }
        Ok(Self {
            daily_subscription_amount,
            daily_redemption_units,
        })
    }

    /// 返回每日申购金额上限。
    #[must_use]
    pub const fn daily_subscription_amount(self) -> Money {
        self.daily_subscription_amount
    }

    /// 返回每日赎回份额上限。
    #[must_use]
    pub const fn daily_redemption_units(self) -> i64 {
        self.daily_redemption_units
    }

    pub(crate) fn write_canonical(self, writer: &mut CanonicalWriter) -> Result<(), FundError> {
        hash_long(
            writer,
            "dailySubscriptionAmountMinorUnits",
            self.daily_subscription_amount.minor_units(),
        )?;
        hash_long(writer, "dailyRedemptionUnits", self.daily_redemption_units)
    }
}

/// 已选择的基金窗口。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct FundWindowScheduleV1 {
    cutoff_tick: i64,
    confirmation_tick: i64,
    settlement_tick: i64,
    quota_day: u64,
}

impl FundWindowScheduleV1 {
    /// 返回 NAV 截止 tick。
    #[must_use]
    pub const fn cutoff_tick(self) -> i64 {
        self.cutoff_tick
    }

    /// 返回最早可处理确认的 tick。
    #[must_use]
    pub const fn confirmation_tick(self) -> i64 {
        self.confirmation_tick
    }

    /// 返回最早可准备账本结算意图的 tick。
    #[must_use]
    pub const fn settlement_tick(self) -> i64 {
        self.settlement_tick
    }

    /// 返回额度所属游戏日。
    #[must_use]
    pub const fn quota_day(self) -> u64 {
        self.quota_day
    }
}

/// 基金定义。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundDefinitionV1 {
    schema_version: u32,
    fund_id: String,
    fund_kind: FundKindV1,
    underlying: FundUnderlyingV1,
    display_name_key: String,
    base_currency: String,
    nav_policy_id: String,
    subscription_policy_id: String,
    redemption_policy_id: String,
    termination_policy_id: String,
    fee_policy: FundFeePolicyV1,
    calendar_policy: FundCalendarPolicyV1,
    quota_policy: FundQuotaPolicyV1,
    definition_hash: String,
}

impl FundDefinitionV1 {
    /// 创建 Stage 5 唯一综合指数基金定义。
    pub fn stage5_composite_index(
        index_id: String,
        fee_policy: FundFeePolicyV1,
        calendar_policy: FundCalendarPolicyV1,
        quota_policy: FundQuotaPolicyV1,
    ) -> Result<Self, FundError> {
        Self::new(
            COMPOSITE_INDEX_FUND_ID.to_owned(),
            FundKindV1::CompositeIndex,
            FundUnderlyingV1::CompositeIndex { index_id },
            "fund.composite-index".to_owned(),
            "CR".to_owned(),
            "composite-index-nav-v1".to_owned(),
            "composite-index-subscription-v1".to_owned(),
            "composite-index-redemption-v1".to_owned(),
            "fund-termination-v1".to_owned(),
            fee_policy,
            calendar_policy,
            quota_policy,
        )
    }

    /// 创建 Stage 5 唯一货币基金定义。
    pub fn stage5_money_market(
        valuation_policy_id: String,
        fee_policy: FundFeePolicyV1,
        calendar_policy: FundCalendarPolicyV1,
        quota_policy: FundQuotaPolicyV1,
    ) -> Result<Self, FundError> {
        Self::new(
            MONEY_MARKET_FUND_ID.to_owned(),
            FundKindV1::MoneyMarket,
            FundUnderlyingV1::MoneyMarket {
                policy_id: valuation_policy_id,
            },
            "fund.money-market".to_owned(),
            "CR".to_owned(),
            "money-market-nav-v1".to_owned(),
            "money-market-subscription-v1".to_owned(),
            "money-market-redemption-v1".to_owned(),
            "fund-termination-v1".to_owned(),
            fee_policy,
            calendar_policy,
            quota_policy,
        )
    }

    /// 创建完整定义；身份由调用方提供，但同一基金书中每种类型最多一个产品。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        fund_id: String,
        fund_kind: FundKindV1,
        underlying: FundUnderlyingV1,
        display_name_key: String,
        base_currency: String,
        nav_policy_id: String,
        subscription_policy_id: String,
        redemption_policy_id: String,
        termination_policy_id: String,
        fee_policy: FundFeePolicyV1,
        calendar_policy: FundCalendarPolicyV1,
        quota_policy: FundQuotaPolicyV1,
    ) -> Result<Self, FundError> {
        let fund_id = require_identifier(fund_id, "fundId", 128)?;
        let display_name_key =
            require_identifier(display_name_key, "displayNameKey", MAX_TEXT_LENGTH)?;
        let base_currency = require_identifier(base_currency, "baseCurrency", 16)?;
        if base_currency != "CR" {
            return Err(invalid_policy(
                "baseCurrency",
                "only the base-game credit currency CR is supported",
            ));
        }
        let nav_policy_id = require_identifier(nav_policy_id, "navPolicyId", 128)?;
        let subscription_policy_id =
            require_identifier(subscription_policy_id, "subscriptionPolicyId", 128)?;
        let redemption_policy_id =
            require_identifier(redemption_policy_id, "redemptionPolicyId", 128)?;
        let termination_policy_id =
            require_identifier(termination_policy_id, "terminationPolicyId", 128)?;
        validate_underlying(fund_kind, &underlying)?;
        let mut definition = Self {
            schema_version: FUND_SCHEMA_VERSION,
            fund_id,
            fund_kind,
            underlying,
            display_name_key,
            base_currency,
            nav_policy_id,
            subscription_policy_id,
            redemption_policy_id,
            termination_policy_id,
            fee_policy,
            calendar_policy,
            quota_policy,
            definition_hash: String::new(),
        };
        definition.definition_hash = definition.compute_hash()?;
        Ok(definition)
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回基金身份。
    #[must_use]
    pub fn fund_id(&self) -> &str {
        &self.fund_id
    }

    /// 返回基金类型。
    #[must_use]
    pub const fn fund_kind(&self) -> FundKindV1 {
        self.fund_kind
    }

    /// 返回底层引用。
    #[must_use]
    pub const fn underlying(&self) -> &FundUnderlyingV1 {
        &self.underlying
    }

    /// 返回显示名本地化键。
    #[must_use]
    pub fn display_name_key(&self) -> &str {
        &self.display_name_key
    }

    /// 返回计价货币身份。
    #[must_use]
    pub fn base_currency(&self) -> &str {
        &self.base_currency
    }

    /// 返回 NAV 政策身份。
    #[must_use]
    pub fn nav_policy_id(&self) -> &str {
        &self.nav_policy_id
    }

    /// 返回申购政策身份。
    #[must_use]
    pub fn subscription_policy_id(&self) -> &str {
        &self.subscription_policy_id
    }

    /// 返回赎回政策身份。
    #[must_use]
    pub fn redemption_policy_id(&self) -> &str {
        &self.redemption_policy_id
    }

    /// 返回终止政策身份。
    #[must_use]
    pub fn termination_policy_id(&self) -> &str {
        &self.termination_policy_id
    }

    /// 返回费率策略。
    #[must_use]
    pub const fn fee_policy(&self) -> FundFeePolicyV1 {
        self.fee_policy
    }

    /// 返回窗口策略。
    #[must_use]
    pub const fn calendar_policy(&self) -> FundCalendarPolicyV1 {
        self.calendar_policy
    }

    /// 返回额度策略。
    #[must_use]
    pub const fn quota_policy(&self) -> FundQuotaPolicyV1 {
        self.quota_policy
    }

    /// 返回定义规范哈希。
    #[must_use]
    pub fn definition_hash(&self) -> &str {
        &self.definition_hash
    }

    /// 重算定义规范哈希。
    pub fn recompute_hash(&self) -> Result<String, FundError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_DEFINITION_V1")?;
        hash_unsigned(&mut writer, "schemaVersion", self.schema_version)?;
        hash_text(&mut writer, "fundId", &self.fund_id)?;
        hash_text(&mut writer, "fundKind", self.fund_kind.persisted_name())?;
        hash_text(
            &mut writer,
            "underlyingKind",
            self.underlying.persisted_kind(),
        )?;
        hash_text(
            &mut writer,
            "underlyingReferenceId",
            self.underlying.reference_id(),
        )?;
        hash_text(&mut writer, "displayNameKey", &self.display_name_key)?;
        hash_text(&mut writer, "baseCurrency", &self.base_currency)?;
        hash_text(&mut writer, "navPolicyId", &self.nav_policy_id)?;
        hash_text(
            &mut writer,
            "subscriptionPolicyId",
            &self.subscription_policy_id,
        )?;
        hash_text(
            &mut writer,
            "redemptionPolicyId",
            &self.redemption_policy_id,
        )?;
        hash_text(
            &mut writer,
            "terminationPolicyId",
            &self.termination_policy_id,
        )?;
        self.fee_policy.write_canonical(&mut writer)?;
        self.calendar_policy.write_canonical(&mut writer)?;
        self.quota_policy.write_canonical(&mut writer)?;
        Ok(writer.finish_hex())
    }
}

/// 官方 NAV 来源。
///
/// 来源是外部认证事实的窄引用。基金领域不解析指数、不读取商品价格、不按目标曲线
/// 推导 NAV，也不允许调用方只传一个无来源数值。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(
    tag = "kind",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase"
)]
pub enum FundNavSourceV1 {
    /// 综合指数认证收盘。
    CompositeIndexClose {
        /// 综合指数身份。
        index_id: String,
        /// 已认证指数快照身份。
        certified_snapshot_id: String,
    },
    /// 货币基金认证估值。
    MoneyMarketValuation {
        /// 货币基金估值政策身份。
        policy_id: String,
        /// 已认证估值身份。
        valuation_id: String,
    },
    /// 06 终止参考价记录的认证 NAV 中位数。
    TerminationMedian {
        /// 终止业务身份。
        termination_id: String,
        /// 06 价格记录系列身份。
        record_series_id: String,
        /// 06 价格记录版本。
        record_version: u32,
    },
}

impl FundNavSourceV1 {
    /// 返回稳定来源类型。
    #[must_use]
    pub const fn persisted_kind(&self) -> &'static str {
        match self {
            Self::CompositeIndexClose { .. } => "COMPOSITE_INDEX_CLOSE",
            Self::MoneyMarketValuation { .. } => "MONEY_MARKET_VALUATION",
            Self::TerminationMedian { .. } => "TERMINATION_MEDIAN",
        }
    }

    fn validate(&self) -> Result<(), FundError> {
        match self {
            Self::CompositeIndexClose {
                index_id,
                certified_snapshot_id,
            } => {
                require_identifier(index_id.clone(), "navSource.indexId", 128)?;
                require_identifier(
                    certified_snapshot_id.clone(),
                    "navSource.certifiedSnapshotId",
                    160,
                )?;
            }
            Self::MoneyMarketValuation {
                policy_id,
                valuation_id,
            } => {
                require_identifier(policy_id.clone(), "navSource.policyId", 128)?;
                require_identifier(valuation_id.clone(), "navSource.valuationId", 160)?;
            }
            Self::TerminationMedian {
                termination_id,
                record_series_id,
                record_version,
            } => {
                require_identifier(termination_id.clone(), "navSource.terminationId", 128)?;
                require_identifier(record_series_id.clone(), "navSource.recordSeriesId", 160)?;
                if *record_version == 0 {
                    return Err(FundError::new(
                        FundErrorCodeV1::InvalidNav,
                        "navSource.recordVersion",
                        "termination record version must be positive",
                    ));
                }
            }
        }
        Ok(())
    }

    pub(crate) fn matches_definition(&self, definition: &FundDefinitionV1) -> bool {
        match (self, definition.fund_kind(), definition.underlying()) {
            (
                Self::CompositeIndexClose { index_id, .. },
                FundKindV1::CompositeIndex,
                FundUnderlyingV1::CompositeIndex { index_id: expected },
            ) => index_id == expected,
            (
                Self::MoneyMarketValuation { policy_id, .. },
                FundKindV1::MoneyMarket,
                FundUnderlyingV1::MoneyMarket {
                    policy_id: expected,
                },
            ) => policy_id == expected,
            (Self::TerminationMedian { .. }, _, _) => true,
            _ => false,
        }
    }

    fn termination_id(&self) -> Option<&str> {
        match self {
            Self::TerminationMedian { termination_id, .. } => Some(termination_id),
            _ => None,
        }
    }

    fn write_canonical(&self, writer: &mut CanonicalWriter) -> Result<(), FundError> {
        hash_text(writer, "sourceKind", self.persisted_kind())?;
        match self {
            Self::CompositeIndexClose {
                index_id,
                certified_snapshot_id,
            } => {
                hash_text(writer, "indexId", index_id)?;
                hash_text(writer, "certifiedSnapshotId", certified_snapshot_id)?;
            }
            Self::MoneyMarketValuation {
                policy_id,
                valuation_id,
            } => {
                hash_text(writer, "policyId", policy_id)?;
                hash_text(writer, "valuationId", valuation_id)?;
            }
            Self::TerminationMedian {
                termination_id,
                record_series_id,
                record_version,
            } => {
                hash_text(writer, "terminationId", termination_id)?;
                hash_text(writer, "recordSeriesId", record_series_id)?;
                hash_unsigned(writer, "recordVersion", *record_version)?;
            }
        }
        Ok(())
    }
}

/// 外部认证的官方 NAV 快照。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct OfficialNavSnapshotV1 {
    snapshot_id: String,
    fund_id: String,
    nav_cutoff_tick: i64,
    game_day: u64,
    published_tick: i64,
    #[serde(serialize_with = "serialize_price")]
    nav: Price,
    source: FundNavSourceV1,
    source_version: String,
    snapshot_hash: String,
}

impl OfficialNavSnapshotV1 {
    /// 创建官方 NAV 快照。
    pub(crate) fn new(
        definition: &FundDefinitionV1,
        cutoff_tick: i64,
        published_tick: i64,
        nav: Price,
        source: FundNavSourceV1,
        source_version: String,
    ) -> Result<Self, FundError> {
        require_non_negative_tick(cutoff_tick, "navCutoffTick")?;
        require_non_negative_tick(published_tick, "publishedTick")?;
        if published_tick < cutoff_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "publishedTick",
                "official NAV cannot be published before its cutoff",
            ));
        }
        source.validate()?;
        if !source.matches_definition(definition) {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidNav,
                "navSource",
                "NAV source does not match the fund type and underlying",
            ));
        }
        let source_version = require_identifier(source_version, "sourceVersion", 128)?;
        let game_day = definition.calendar_policy().game_day(cutoff_tick)?;
        let snapshot_id = derive_snapshot_id(
            definition.fund_id(),
            cutoff_tick,
            nav,
            &source,
            &source_version,
        )?;
        let mut snapshot = Self {
            snapshot_id,
            fund_id: definition.fund_id().to_owned(),
            nav_cutoff_tick: cutoff_tick,
            game_day,
            published_tick,
            nav,
            source,
            source_version,
            snapshot_hash: String::new(),
        };
        snapshot.snapshot_hash = snapshot.compute_hash()?;
        Ok(snapshot)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        snapshot_id: String,
        fund_id: String,
        nav_cutoff_tick: i64,
        game_day: u64,
        published_tick: i64,
        nav: Price,
        source: FundNavSourceV1,
        source_version: String,
        snapshot_hash: String,
    ) -> Result<Self, FundError> {
        let value = Self {
            snapshot_id: require_identifier(snapshot_id, "navSnapshot.snapshotId", 160)?,
            fund_id: require_identifier(fund_id, "navSnapshot.fundId", 128)?,
            nav_cutoff_tick,
            game_day,
            published_tick,
            nav,
            source,
            source_version: require_identifier(source_version, "navSnapshot.sourceVersion", 128)?,
            snapshot_hash: require_hash(snapshot_hash, "navSnapshot.snapshotHash")?,
        };
        require_non_negative_tick(value.nav_cutoff_tick, "navSnapshot.navCutoffTick")?;
        require_non_negative_tick(value.published_tick, "navSnapshot.publishedTick")?;
        if value.published_tick < value.nav_cutoff_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "navSnapshot.publishedTick",
                "official NAV cannot be published before its cutoff",
            ));
        }
        value.source.validate()?;
        if value.snapshot_id
            != derive_snapshot_id(
                &value.fund_id,
                value.nav_cutoff_tick,
                value.nav,
                &value.source,
                &value.source_version,
            )?
            || value.snapshot_hash != value.compute_hash()?
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "navSnapshot",
                "official NAV identity or hash mismatch",
            ));
        }
        Ok(value)
    }

    /// 返回快照身份。
    #[must_use]
    pub fn snapshot_id(&self) -> &str {
        &self.snapshot_id
    }

    /// 返回基金身份。
    #[must_use]
    pub fn fund_id(&self) -> &str {
        &self.fund_id
    }

    /// 返回 NAV 截止 tick。
    #[must_use]
    pub const fn nav_cutoff_tick(&self) -> i64 {
        self.nav_cutoff_tick
    }

    /// 返回 NAV 所属游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回认证发布 tick。
    #[must_use]
    pub const fn published_tick(&self) -> i64 {
        self.published_tick
    }

    /// 返回官方 NAV。
    #[must_use]
    pub const fn nav(&self) -> Price {
        self.nav
    }

    /// 返回认证来源。
    #[must_use]
    pub const fn source(&self) -> &FundNavSourceV1 {
        &self.source
    }

    /// 返回认证来源版本。
    #[must_use]
    pub fn source_version(&self) -> &str {
        &self.source_version
    }

    /// 返回快照规范哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }

    /// 重算快照规范哈希。
    pub fn recompute_hash(&self) -> Result<String, FundError> {
        self.compute_hash()
    }

    pub(crate) fn termination_id(&self) -> Option<&str> {
        self.source.termination_id()
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_NAV_SNAPSHOT_V1")?;
        hash_text(&mut writer, "snapshotId", &self.snapshot_id)?;
        hash_text(&mut writer, "fundId", &self.fund_id)?;
        hash_long(&mut writer, "navCutoffTick", self.nav_cutoff_tick)?;
        hash_unsigned_u64(&mut writer, "gameDay", self.game_day)?;
        hash_long(&mut writer, "publishedTick", self.published_tick)?;
        hash_long(&mut writer, "navRaw", self.nav.raw())?;
        self.source.write_canonical(&mut writer)?;
        hash_text(&mut writer, "sourceVersion", &self.source_version)?;
        Ok(writer.finish_hex())
    }
}

/// 基金终止生命周期状态。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum FundTerminationStatusV1 {
    /// 正常接受申赎。
    Active,
    /// 已停止新申赎，等待最后一批确认和在途结算完成。
    TerminationPending,
    /// 已记录最终认证 NAV，不再接受申赎或新的终止状态变更。
    Terminated,
}

impl FundTerminationStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Active => "ACTIVE",
            Self::TerminationPending => "TERMINATION_PENDING",
            Self::Terminated => "TERMINATED",
        }
    }
}

/// 单基金生命周期运行状态。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundRuntimeStateV1 {
    pub(crate) status: FundTerminationStatusV1,
    pub(crate) termination_id: Option<String>,
    pub(crate) termination_started_tick: Option<i64>,
    pub(crate) termination_completed_tick: Option<i64>,
    pub(crate) final_nav_snapshot_id: Option<String>,
    #[serde(serialize_with = "serialize_option_price")]
    pub(crate) final_nav: Option<Price>,
    pub(crate) runtime_hash: String,
}

impl FundRuntimeStateV1 {
    pub(crate) fn active() -> Result<Self, FundError> {
        let mut value = Self {
            status: FundTerminationStatusV1::Active,
            termination_id: None,
            termination_started_tick: None,
            termination_completed_tick: None,
            final_nav_snapshot_id: None,
            final_nav: None,
            runtime_hash: String::new(),
        };
        value.runtime_hash = value.compute_hash()?;
        Ok(value)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        status: FundTerminationStatusV1,
        termination_id: Option<String>,
        termination_started_tick: Option<i64>,
        termination_completed_tick: Option<i64>,
        final_nav_snapshot_id: Option<String>,
        final_nav: Option<i64>,
        runtime_hash: String,
    ) -> Result<Self, FundError> {
        let value = Self {
            status,
            termination_id,
            termination_started_tick,
            termination_completed_tick,
            final_nav_snapshot_id,
            final_nav: final_nav
                .map(Price::from_raw)
                .transpose()
                .map_err(FundError::from)?,
            runtime_hash: require_hash(runtime_hash, "fundRuntime.runtimeHash")?,
        };
        value.validate()?;
        if value.runtime_hash != value.compute_hash()? {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundRuntime.runtimeHash",
                "fund runtime hash mismatch",
            ));
        }
        Ok(value)
    }

    /// 返回终止状态。
    #[must_use]
    pub const fn status(&self) -> FundTerminationStatusV1 {
        self.status
    }

    /// 返回终止业务身份。
    #[must_use]
    pub fn termination_id(&self) -> Option<&str> {
        self.termination_id.as_deref()
    }

    /// 返回终止开始 tick。
    #[must_use]
    pub const fn termination_started_tick(&self) -> Option<i64> {
        self.termination_started_tick
    }

    /// 返回终止完成 tick。
    #[must_use]
    pub const fn termination_completed_tick(&self) -> Option<i64> {
        self.termination_completed_tick
    }

    /// 返回最终 NAV 快照身份。
    #[must_use]
    pub fn final_nav_snapshot_id(&self) -> Option<&str> {
        self.final_nav_snapshot_id.as_deref()
    }

    /// 返回最终认证 NAV。
    #[must_use]
    pub const fn final_nav(&self) -> Option<Price> {
        self.final_nav
    }

    /// 返回运行状态规范哈希。
    #[must_use]
    pub fn runtime_hash(&self) -> &str {
        &self.runtime_hash
    }

    pub(crate) fn refresh_hash(&mut self) -> Result<(), FundError> {
        self.validate()?;
        self.runtime_hash = self.compute_hash()?;
        Ok(())
    }

    pub(crate) fn recompute_hash(&self) -> Result<String, FundError> {
        self.compute_hash()
    }

    pub(crate) fn validate(&self) -> Result<(), FundError> {
        let coupling = match self.status {
            FundTerminationStatusV1::Active => {
                self.termination_id.is_none()
                    && self.termination_started_tick.is_none()
                    && self.termination_completed_tick.is_none()
                    && self.final_nav_snapshot_id.is_none()
                    && self.final_nav.is_none()
            }
            FundTerminationStatusV1::TerminationPending => {
                self.termination_id.is_some()
                    && self.termination_started_tick.is_some()
                    && self.termination_completed_tick.is_none()
                    && self.final_nav_snapshot_id.is_none()
                    && self.final_nav.is_none()
            }
            FundTerminationStatusV1::Terminated => {
                self.termination_id.is_some()
                    && self.termination_started_tick.is_some()
                    && self.termination_completed_tick.is_some()
                    && self.final_nav_snapshot_id.is_some()
                    && self.final_nav.is_some()
            }
        };
        if !coupling {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundRuntime",
                "fund termination fields do not close for the current status",
            ));
        }
        if let Some(value) = &self.termination_id {
            require_identifier(value.clone(), "terminationId", 128)?;
        }
        if let Some(value) = &self.final_nav_snapshot_id {
            require_identifier(value.clone(), "finalNavSnapshotId", 160)?;
        }
        for value in [
            self.termination_started_tick,
            self.termination_completed_tick,
        ]
        .into_iter()
        .flatten()
        {
            require_non_negative_tick(value, "terminationTick")?;
        }
        if let (Some(start), Some(end)) = (
            self.termination_started_tick,
            self.termination_completed_tick,
        ) {
            if end < start {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidTime,
                    "terminationCompletedTick",
                    "termination cannot complete before it starts",
                ));
            }
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_RUNTIME_STATE_V1")?;
        hash_text(&mut writer, "status", self.status.persisted_name())?;
        hash_optional_text(&mut writer, "terminationId", self.termination_id.as_deref())?;
        hash_optional_long(
            &mut writer,
            "terminationStartedTick",
            self.termination_started_tick,
        )?;
        hash_optional_long(
            &mut writer,
            "terminationCompletedTick",
            self.termination_completed_tick,
        )?;
        hash_optional_text(
            &mut writer,
            "finalNavSnapshotId",
            self.final_nav_snapshot_id.as_deref(),
        )?;
        hash_optional_long(&mut writer, "finalNavRaw", self.final_nav.map(Price::raw))?;
        Ok(writer.finish_hex())
    }
}

/// 已完成的基金终止不可变记录。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundTerminationRecordV1 {
    record_id: String,
    fund_id: String,
    termination_id: String,
    started_tick: i64,
    completed_tick: i64,
    final_nav_snapshot_id: String,
    certified_game_day: u64,
    #[serde(serialize_with = "serialize_price")]
    final_nav: Price,
    source_version: String,
    record_hash: String,
}

impl FundTerminationRecordV1 {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        fund_id: String,
        termination_id: String,
        started_tick: i64,
        completed_tick: i64,
        final_nav_snapshot_id: String,
        certified_game_day: u64,
        final_nav: Price,
        source_version: String,
    ) -> Result<Self, FundError> {
        let fund_id = require_identifier(fund_id, "fundId", 128)?;
        let termination_id = require_identifier(termination_id, "terminationId", 128)?;
        require_non_negative_tick(started_tick, "startedTick")?;
        require_non_negative_tick(completed_tick, "completedTick")?;
        if completed_tick < started_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "completedTick",
                "termination completion precedes its start",
            ));
        }
        let final_nav_snapshot_id =
            require_identifier(final_nav_snapshot_id, "finalNavSnapshotId", 160)?;
        let source_version = require_identifier(source_version, "sourceVersion", 128)?;
        let record_id = derive_termination_record_id(&fund_id, &termination_id)?;
        let mut value = Self {
            record_id,
            fund_id,
            termination_id,
            started_tick,
            completed_tick,
            final_nav_snapshot_id,
            certified_game_day,
            final_nav,
            source_version,
            record_hash: String::new(),
        };
        value.record_hash = value.compute_hash()?;
        Ok(value)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        record_id: String,
        fund_id: String,
        termination_id: String,
        started_tick: i64,
        completed_tick: i64,
        final_nav_snapshot_id: String,
        certified_game_day: u64,
        final_nav: Price,
        source_version: String,
        record_hash: String,
    ) -> Result<Self, FundError> {
        let value = Self {
            record_id: require_identifier(record_id, "terminationRecord.recordId", 160)?,
            fund_id: require_identifier(fund_id, "terminationRecord.fundId", 128)?,
            termination_id: require_identifier(
                termination_id,
                "terminationRecord.terminationId",
                128,
            )?,
            started_tick,
            completed_tick,
            final_nav_snapshot_id: require_identifier(
                final_nav_snapshot_id,
                "terminationRecord.finalNavSnapshotId",
                160,
            )?,
            certified_game_day,
            final_nav,
            source_version: require_identifier(
                source_version,
                "terminationRecord.sourceVersion",
                128,
            )?,
            record_hash: require_hash(record_hash, "terminationRecord.recordHash")?,
        };
        value.validate()?;
        Ok(value)
    }

    /// 返回终止记录身份。
    #[must_use]
    pub fn record_id(&self) -> &str {
        &self.record_id
    }

    /// 返回基金身份。
    #[must_use]
    pub fn fund_id(&self) -> &str {
        &self.fund_id
    }

    /// 返回终止业务身份。
    #[must_use]
    pub fn termination_id(&self) -> &str {
        &self.termination_id
    }

    /// 返回终止开始 tick。
    #[must_use]
    pub const fn started_tick(&self) -> i64 {
        self.started_tick
    }

    /// 返回终止完成 tick。
    #[must_use]
    pub const fn completed_tick(&self) -> i64 {
        self.completed_tick
    }

    /// 返回最终 NAV 快照身份。
    #[must_use]
    pub fn final_nav_snapshot_id(&self) -> &str {
        &self.final_nav_snapshot_id
    }

    /// 返回认证 NAV 所属游戏日。
    #[must_use]
    pub const fn certified_game_day(&self) -> u64 {
        self.certified_game_day
    }

    /// 返回最终认证 NAV。
    #[must_use]
    pub const fn final_nav(&self) -> Price {
        self.final_nav
    }

    /// 返回认证来源版本。
    #[must_use]
    pub fn source_version(&self) -> &str {
        &self.source_version
    }

    /// 返回终止记录规范哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 重算终止记录规范哈希。
    pub fn recompute_hash(&self) -> Result<String, FundError> {
        self.compute_hash()
    }

    pub(crate) fn validate(&self) -> Result<(), FundError> {
        if self.record_id != derive_termination_record_id(&self.fund_id, &self.termination_id)? {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "terminationRecord.recordId",
                "termination record identity does not match its business keys",
            ));
        }
        require_identifier(self.fund_id.clone(), "terminationRecord.fundId", 128)?;
        require_identifier(
            self.termination_id.clone(),
            "terminationRecord.terminationId",
            128,
        )?;
        require_identifier(
            self.final_nav_snapshot_id.clone(),
            "terminationRecord.finalNavSnapshotId",
            160,
        )?;
        require_identifier(
            self.source_version.clone(),
            "terminationRecord.sourceVersion",
            128,
        )?;
        require_non_negative_tick(self.started_tick, "terminationRecord.startedTick")?;
        require_non_negative_tick(self.completed_tick, "terminationRecord.completedTick")?;
        if self.completed_tick < self.started_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "terminationRecord.completedTick",
                "termination record completion precedes its start",
            ));
        }
        if self.recompute_hash()? != self.record_hash {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "terminationRecord.recordHash",
                "termination record hash mismatch",
            ));
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_TERMINATION_RECORD_V1")?;
        hash_text(&mut writer, "recordId", &self.record_id)?;
        hash_text(&mut writer, "fundId", &self.fund_id)?;
        hash_text(&mut writer, "terminationId", &self.termination_id)?;
        hash_long(&mut writer, "startedTick", self.started_tick)?;
        hash_long(&mut writer, "completedTick", self.completed_tick)?;
        hash_text(
            &mut writer,
            "finalNavSnapshotId",
            &self.final_nav_snapshot_id,
        )?;
        hash_unsigned_u64(&mut writer, "certifiedGameDay", self.certified_game_day)?;
        hash_long(&mut writer, "finalNavRaw", self.final_nav.raw())?;
        hash_text(&mut writer, "sourceVersion", &self.source_version)?;
        Ok(writer.finish_hex())
    }
}

pub(crate) fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, FundError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidIdentifier,
            field,
            "identifier must be bounded visible ASCII without spaces",
        ));
    }
    Ok(value)
}

pub(crate) fn require_hash(value: String, field: &'static str) -> Result<String, FundError> {
    if value.len() != HASH_HEX_LENGTH
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidIdentifier,
            field,
            "hash must be exactly 64 lower-case hexadecimal characters",
        ));
    }
    Ok(value)
}

pub(crate) fn require_non_negative_tick(tick: i64, field: &'static str) -> Result<(), FundError> {
    if tick < 0 {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidTime,
            field,
            "tick must be non-negative",
        ));
    }
    Ok(())
}

pub(crate) fn checked_add(left: i64, right: i64, field: &'static str) -> Result<i64, FundError> {
    left.checked_add(right).ok_or_else(|| arithmetic(field))
}

pub(crate) fn canonical_writer(domain: &str) -> Result<CanonicalWriter, FundError> {
    CanonicalWriter::new(domain).map_err(FundError::from)
}

pub(crate) fn hash_text(
    writer: &mut CanonicalWriter,
    _tag: &str,
    value: &str,
) -> Result<(), FundError> {
    writer.text(value).map_err(FundError::from)
}

pub(crate) fn hash_long(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: i64,
) -> Result<(), FundError> {
    writer.signed_long(tag, value).map_err(FundError::from)
}

pub(crate) fn hash_unsigned(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: u32,
) -> Result<(), FundError> {
    writer.unsigned_int(tag, value).map_err(FundError::from)
}

pub(crate) fn hash_unsigned_u64(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: u64,
) -> Result<(), FundError> {
    let value = i64::try_from(value).map_err(|_| arithmetic("u64 field exceeds signed long"))?;
    hash_long(writer, tag, value)
}

pub(crate) fn hash_optional_text(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: Option<&str>,
) -> Result<(), FundError> {
    writer.optional_text(tag, value).map_err(FundError::from)
}

pub(crate) fn hash_optional_long(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: Option<i64>,
) -> Result<(), FundError> {
    writer
        .optional_signed_long(tag, value)
        .map_err(FundError::from)
}

pub(crate) fn arithmetic(field: &'static str) -> FundError {
    FundError::new(
        FundErrorCodeV1::ArithmeticOverflow,
        field,
        "checked arithmetic overflowed",
    )
}

pub(crate) fn invalid_policy(field: &'static str, diagnostic: &'static str) -> FundError {
    FundError::new(FundErrorCodeV1::InvalidPolicy, field, diagnostic)
}

fn fee_amount(gross: Money, ppm: i64, field: &'static str) -> Result<Money, FundError> {
    if gross.minor_units() <= 0 {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidPolicy,
            field,
            "fee gross amount must be positive",
        ));
    }
    let value =
        mul_div_ceiling(gross.minor_units(), ppm, FEE_PPM_DENOMINATOR).map_err(FundError::from)?;
    Ok(Money::from_minor_units(value))
}

fn validate_underlying(
    fund_kind: FundKindV1,
    underlying: &FundUnderlyingV1,
) -> Result<(), FundError> {
    match (fund_kind, underlying) {
        (FundKindV1::CompositeIndex, FundUnderlyingV1::CompositeIndex { index_id }) => {
            require_identifier(index_id.clone(), "underlying.indexId", 128)?;
        }
        (FundKindV1::MoneyMarket, FundUnderlyingV1::MoneyMarket { policy_id }) => {
            require_identifier(policy_id.clone(), "underlying.policyId", 128)?;
        }
        _ => {
            return Err(invalid_policy(
                "underlying",
                "fund kind and underlying reference type do not match",
            ));
        }
    }
    Ok(())
}

fn derive_snapshot_id(
    fund_id: &str,
    cutoff_tick: i64,
    nav: Price,
    source: &FundNavSourceV1,
    source_version: &str,
) -> Result<String, FundError> {
    let mut writer = canonical_writer("SXB_FUND_NAV_IDENTITY_V1")?;
    hash_text(&mut writer, "fundId", fund_id)?;
    hash_long(&mut writer, "navCutoffTick", cutoff_tick)?;
    hash_long(&mut writer, "navRaw", nav.raw())?;
    source.write_canonical(&mut writer)?;
    hash_text(&mut writer, "sourceVersion", source_version)?;
    Ok(format!("fund-nav-{}", &writer.finish_hex()[..32]))
}

fn derive_termination_record_id(fund_id: &str, termination_id: &str) -> Result<String, FundError> {
    let mut writer = canonical_writer("SXB_FUND_TERMINATION_RECORD_ID_V1")?;
    hash_text(&mut writer, "fundId", fund_id)?;
    hash_text(&mut writer, "terminationId", termination_id)?;
    Ok(format!("fund-termination-{}", &writer.finish_hex()[..32]))
}

pub(crate) fn serialize_money<S>(value: &Money, serializer: S) -> Result<S::Ok, S::Error>
where
    S: serde::Serializer,
{
    serializer.serialize_i64(value.minor_units())
}

pub(crate) fn serialize_price<S>(value: &Price, serializer: S) -> Result<S::Ok, S::Error>
where
    S: serde::Serializer,
{
    serializer.serialize_i64(value.raw())
}

pub(crate) fn serialize_option_price<S>(
    value: &Option<Price>,
    serializer: S,
) -> Result<S::Ok, S::Error>
where
    S: serde::Serializer,
{
    match value {
        Some(price) => serializer.serialize_some(&price.raw()),
        None => serializer.serialize_none(),
    }
}

pub(crate) fn serialize_option_money<S>(
    value: &Option<Money>,
    serializer: S,
) -> Result<S::Ok, S::Error>
where
    S: serde::Serializer,
{
    match value {
        Some(money) => serializer.serialize_some(&money.minor_units()),
        None => serializer.serialize_none(),
    }
}
