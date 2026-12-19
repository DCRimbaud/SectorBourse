//! Stage 5 一次性玩家 IPO 候选、披露、路演、定价、托管解禁和恢复合同。
//! 本模块只计算不可变发行条款、稳定业务键、现金转移意图和托管状态，不持有钱包、账本、
//! 资产或游戏市场对象。应用层必须先持久化这里产生的计划，再通过统一账本和钱包意图执行。
//!
//! 已冻结边界：发行政策仅为 `ipo-backing-v1`，净募集固定按 40%/30%/30% 分配；本模块不支持
//! 增发、回购、做假账、稽查、空壳、控制权变更或公司持续管理。
//!
//! 已知风险：当前快照只验证领域状态和规范哈希，尚未接入 `sector_bourse.gen.<id>.corporate`
//! owner part、根提交、钱包 PREPARED/APPLIED journal 或跨语言 ABI。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Money, RatePpm};

const IPO_POLICY_ID: &str = "ipo-backing-v1";
const IPO_POLICY_VERSION: u32 = 1;
const IPO_DISCOUNT_PPM: i64 = 300_000;
const IPO_UNDERWRITING_FEE_PPM: i64 = 30_000;
const IPO_MIN_FLOAT_PPM: i64 = 100_000;
const IPO_MAX_FLOAT_PPM: i64 = 490_000;
const IPO_FOUNDER_IMMEDIATE_PPM: i64 = 400_000;
const IPO_TRANCHE_90_PPM: i64 = 300_000;
const IPO_TRANCHE_180_PPM: i64 = 300_000;
const IPO_ROADSHOW_DAYS: u64 = 30;
const IPO_TRANCHE_90_DAY_OFFSET: u64 = 90;
const IPO_TRANCHE_180_DAY_OFFSET: u64 = 180;
const IPO_MIN_OPERATING_HISTORY_DAYS: u32 = 90;
const IPO_MIN_ASSET_COVERAGE_PPM: i64 = 750_000;
const RATE_PPM_DENOMINATOR: i128 = 1_000_000;

const DISCLOSURE_HASH_DOMAIN: &str = "SXB_IPO_DISCLOSURE_V1";
const SUBMISSION_HASH_DOMAIN: &str = "SXB_IPO_SUBMISSION_V1";
const ROADSHOW_HASH_DOMAIN: &str = "SXB_IPO_ROADSHOW_V1";
const PRICING_HASH_DOMAIN: &str = "SXB_IPO_PRICING_V1";
const INTENT_HASH_DOMAIN: &str = "SXB_IPO_CASH_INTENT_V1";
const PLAN_HASH_DOMAIN: &str = "SXB_IPO_LISTING_PLAN_V1";
const TRANCHE_PLAN_HASH_DOMAIN: &str = "SXB_IPO_TRANCHE_PLAN_V1";
const ESCROW_HASH_DOMAIN: &str = "SXB_IPO_ESCROW_V1";
const CANCELLATION_HASH_DOMAIN: &str = "SXB_IPO_CANCELLATION_V1";
const APPLICATION_HASH_DOMAIN: &str = "SXB_IPO_APPLICATION_V1";
const BOOK_HASH_DOMAIN: &str = "SXB_IPO_APPLICATION_BOOK_V1";

/// Stage 5 固定 IPO 政策。
///
/// 本类型只能从已发布政策构造；字段全部参与输入校验和业务键派生，禁止调用方只替换某一项
/// 比例后继续使用同一 `policyId`。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct IpoPolicyV1 {
    policy_id: &'static str,
    version: u32,
    discount_ppm: i64,
    underwriting_fee_ppm: i64,
    minimum_float_ppm: i64,
    maximum_float_ppm: i64,
    founder_immediate_ppm: i64,
    tranche_90_ppm: i64,
    tranche_180_ppm: i64,
    roadshow_days: u64,
    tranche_90_day_offset: u64,
    tranche_180_day_offset: u64,
    minimum_operating_history_days: u32,
    minimum_asset_coverage_ppm: i64,
}

impl IpoPolicyV1 {
    /// 返回当前唯一启用的 `ipo-backing-v1` 政策。
    #[must_use]
    pub const fn stage5_v1() -> Self {
        Self {
            policy_id: IPO_POLICY_ID,
            version: IPO_POLICY_VERSION,
            discount_ppm: IPO_DISCOUNT_PPM,
            underwriting_fee_ppm: IPO_UNDERWRITING_FEE_PPM,
            minimum_float_ppm: IPO_MIN_FLOAT_PPM,
            maximum_float_ppm: IPO_MAX_FLOAT_PPM,
            founder_immediate_ppm: IPO_FOUNDER_IMMEDIATE_PPM,
            tranche_90_ppm: IPO_TRANCHE_90_PPM,
            tranche_180_ppm: IPO_TRANCHE_180_PPM,
            roadshow_days: IPO_ROADSHOW_DAYS,
            tranche_90_day_offset: IPO_TRANCHE_90_DAY_OFFSET,
            tranche_180_day_offset: IPO_TRANCHE_180_DAY_OFFSET,
            minimum_operating_history_days: IPO_MIN_OPERATING_HISTORY_DAYS,
            minimum_asset_coverage_ppm: IPO_MIN_ASSET_COVERAGE_PPM,
        }
    }

    /// 返回规范政策标识。
    #[must_use]
    pub const fn policy_id(self) -> &'static str {
        self.policy_id
    }

    /// 返回政策版本。
    #[must_use]
    pub const fn version(self) -> u32 {
        self.version
    }

    /// 返回发行折价百万分率。
    #[must_use]
    pub const fn discount_ppm(self) -> i64 {
        self.discount_ppm
    }

    /// 返回承销费百万分率。
    #[must_use]
    pub const fn underwriting_fee_ppm(self) -> i64 {
        self.underwriting_fee_ppm
    }

    /// 返回最低公众流通比例百万分率。
    #[must_use]
    pub const fn minimum_float_ppm(self) -> i64 {
        self.minimum_float_ppm
    }

    /// 返回最高公众流通比例百万分率。
    #[must_use]
    pub const fn maximum_float_ppm(self) -> i64 {
        self.maximum_float_ppm
    }

    /// 返回挂牌时即时进入创始人可用资金的净募集比例。
    #[must_use]
    pub const fn founder_immediate_ppm(self) -> i64 {
        self.founder_immediate_ppm
    }

    /// 返回 T90 托管比例。
    #[must_use]
    pub const fn tranche_90_ppm(self) -> i64 {
        self.tranche_90_ppm
    }

    /// 返回 T180 托管比例。
    #[must_use]
    pub const fn tranche_180_ppm(self) -> i64 {
        self.tranche_180_ppm
    }

    /// 返回路演天数。
    #[must_use]
    pub const fn roadshow_days(self) -> u64 {
        self.roadshow_days
    }

    /// 返回 T90 解禁相对挂牌日的偏移。
    #[must_use]
    pub const fn tranche_90_day_offset(self) -> u64 {
        self.tranche_90_day_offset
    }

    /// 返回 T180 解禁相对挂牌日的偏移。
    #[must_use]
    pub const fn tranche_180_day_offset(self) -> u64 {
        self.tranche_180_day_offset
    }

    /// 返回申请前所需最短经营历史。
    #[must_use]
    pub const fn minimum_operating_history_days(self) -> u32 {
        self.minimum_operating_history_days
    }

    /// 返回资产覆盖最低百万分率。
    #[must_use]
    pub const fn minimum_asset_coverage_ppm(self) -> i64 {
        self.minimum_asset_coverage_ppm
    }
}

/// IPO 披露输入。
///
/// 构造器会拒绝空资产、不足 90 日经营历史、非正收入或利润、低于 75% 的资产覆盖、开放重大事件
/// 以及未清偿义务。输入只是待验证数据，不直接成为可发行状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoDisclosureInputV1 {
    /// 披露稳定身份。
    pub disclosure_id: String,
    /// 披露所属公司。
    pub company_id: String,
    /// 单调递增的披露版本。
    pub disclosure_version: u32,
    /// 披露截点游戏日。
    pub as_of_day: u64,
    /// 资产基准稳定身份。
    pub asset_basis_id: String,
    /// 资产基准规范哈希。
    pub asset_basis_hash: String,
    /// 覆盖资产数量。
    pub asset_count: u32,
    /// 已观察经营历史天数。
    pub operating_history_days: u32,
    /// 90 日收入基线。
    pub base_revenue: Money,
    /// 90 日利润基线。
    pub base_profit: Money,
    /// 当前资产覆盖百万分率。
    pub asset_coverage: RatePpm,
    /// 是否存在开放重大事件。
    pub material_events_open: bool,
    /// 是否已确认全部既有义务清零。
    pub obligations_clear: bool,
}

/// 已校验且不可变的 IPO 资产披露。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoDisclosureV1 {
    disclosure_id: String,
    company_id: String,
    disclosure_version: u32,
    as_of_day: u64,
    asset_basis_id: String,
    asset_basis_hash: String,
    asset_count: u32,
    operating_history_days: u32,
    base_revenue: Money,
    base_profit: Money,
    asset_coverage: RatePpm,
    material_events_open: bool,
    obligations_clear: bool,
    disclosure_hash: String,
}

impl IpoDisclosureV1 {
    /// 创建一份通过 Stage 5 最低准入的披露。
    pub fn new(input: IpoDisclosureInputV1) -> Result<Self, IpoError> {
        let disclosure_id = require_identifier(input.disclosure_id, "disclosureId", 128)?;
        let company_id = require_identifier(input.company_id, "companyId", 128)?;
        let asset_basis_id = require_identifier(input.asset_basis_id, "assetBasisId", 128)?;
        let asset_basis_hash = require_hash(input.asset_basis_hash, "assetBasisHash")?;
        require_java_long(input.as_of_day, "asOfDay")?;
        if input.disclosure_version == 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidDisclosure,
                "disclosureVersion must be positive",
            ));
        }
        if input.asset_count == 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InsufficientAssets,
                "IPO disclosure must cover at least one asset",
            ));
        }
        if input.operating_history_days < IPO_MIN_OPERATING_HISTORY_DAYS {
            return Err(IpoError::new(
                IpoErrorCodeV1::InsufficientAssets,
                "IPO candidate requires at least 90 operating-history days",
            ));
        }
        if input.base_revenue.minor_units() <= 0 || input.base_profit.minor_units() <= 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InsufficientAssets,
                "base revenue and profit must both be positive",
            ));
        }
        if input.asset_coverage.ppm() < IPO_MIN_ASSET_COVERAGE_PPM {
            return Err(IpoError::new(
                IpoErrorCodeV1::InsufficientAssets,
                "asset coverage is below the 75 percent IPO threshold",
            ));
        }
        if input.material_events_open {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidDisclosure,
                "IPO disclosure cannot contain open material events",
            ));
        }
        if !input.obligations_clear {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidDisclosure,
                "IPO disclosure requires cleared obligations",
            ));
        }
        let mut disclosure = Self {
            disclosure_id,
            company_id,
            disclosure_version: input.disclosure_version,
            as_of_day: input.as_of_day,
            asset_basis_id,
            asset_basis_hash,
            asset_count: input.asset_count,
            operating_history_days: input.operating_history_days,
            base_revenue: input.base_revenue,
            base_profit: input.base_profit,
            asset_coverage: input.asset_coverage,
            material_events_open: input.material_events_open,
            obligations_clear: input.obligations_clear,
            disclosure_hash: String::new(),
        };
        disclosure.disclosure_hash = disclosure.compute_hash()?;
        Ok(disclosure)
    }

    /// 返回披露身份。
    #[must_use]
    pub fn disclosure_id(&self) -> &str {
        &self.disclosure_id
    }

    /// 返回披露所属公司。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回披露版本。
    #[must_use]
    pub const fn disclosure_version(&self) -> u32 {
        self.disclosure_version
    }

    /// 返回披露截点游戏日。
    #[must_use]
    pub const fn as_of_day(&self) -> u64 {
        self.as_of_day
    }

    /// 返回资产基准身份。
    #[must_use]
    pub fn asset_basis_id(&self) -> &str {
        &self.asset_basis_id
    }

    /// 返回资产基准哈希。
    #[must_use]
    pub fn asset_basis_hash(&self) -> &str {
        &self.asset_basis_hash
    }

    /// 返回覆盖资产数量。
    #[must_use]
    pub const fn asset_count(&self) -> u32 {
        self.asset_count
    }

    /// 返回经营历史天数。
    #[must_use]
    pub const fn operating_history_days(&self) -> u32 {
        self.operating_history_days
    }

    /// 返回收入基线。
    #[must_use]
    pub const fn base_revenue(&self) -> Money {
        self.base_revenue
    }

    /// 返回利润基线。
    #[must_use]
    pub const fn base_profit(&self) -> Money {
        self.base_profit
    }

    /// 返回资产覆盖。
    #[must_use]
    pub const fn asset_coverage(&self) -> RatePpm {
        self.asset_coverage
    }

    /// 返回是否存在开放重大事件。
    #[must_use]
    pub const fn material_events_open(&self) -> bool {
        self.material_events_open
    }

    /// 返回既有义务是否已清零。
    #[must_use]
    pub const fn obligations_clear(&self) -> bool {
        self.obligations_clear
    }

    /// 返回规范披露哈希。
    #[must_use]
    pub fn disclosure_hash(&self) -> &str {
        &self.disclosure_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(DISCLOSURE_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.disclosure_id)?;
        hash_text(&mut writer, &self.company_id)?;
        writer
            .unsigned_int("disclosureVersion", self.disclosure_version)
            .map_err(canonical_error)?;
        hash_long(&mut writer, self.as_of_day, "asOfDay")?;
        hash_text(&mut writer, &self.asset_basis_id)?;
        hash_text(&mut writer, &self.asset_basis_hash)?;
        writer
            .unsigned_int("assetCount", self.asset_count)
            .map_err(canonical_error)?;
        writer
            .unsigned_int("operatingHistoryDays", self.operating_history_days)
            .map_err(canonical_error)?;
        hash_money(&mut writer, "baseRevenueMinorUnits", self.base_revenue)?;
        hash_money(&mut writer, "baseProfitMinorUnits", self.base_profit)?;
        hash_long(
            &mut writer,
            u64::try_from(self.asset_coverage.ppm()).map_err(|_| {
                IpoError::new(
                    IpoErrorCodeV1::InvalidDisclosure,
                    "asset coverage must be non-negative",
                )
            })?,
            "assetCoveragePpm",
        )?;
        hash_bool(&mut writer, "materialEventsOpen", self.material_events_open)?;
        hash_bool(&mut writer, "obligationsClear", self.obligations_clear)?;
        Ok(writer.finish_hex())
    }
}

/// 一次性玩家 IPO 申请输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoApplicationSubmissionInputV1 {
    /// 玩家可见申请稳定身份。
    pub application_id: String,
    /// 玩家身份。
    pub player_id: String,
    /// 玩家公司身份。
    pub company_id: String,
    /// 计划挂牌标的身份。
    pub instrument_id: String,
    /// 请求使用的政策标识。
    pub policy_id: String,
    /// 请求使用的政策版本。
    pub policy_version: u32,
    /// 申请提交游戏日。
    pub submitted_day: u64,
    /// 已校验披露。
    pub disclosure: IpoDisclosureV1,
}

/// 已校验的一次性 IPO 申请。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoApplicationSubmissionV1 {
    application_id: String,
    player_id: String,
    company_id: String,
    instrument_id: String,
    policy: IpoPolicyV1,
    submitted_day: u64,
    disclosure: IpoDisclosureV1,
    submission_hash: String,
}

impl IpoApplicationSubmissionV1 {
    /// 创建申请并验证政策、身份和披露绑定。
    pub fn new(input: IpoApplicationSubmissionInputV1) -> Result<Self, IpoError> {
        let policy = IpoPolicyV1::stage5_v1();
        let application_id = require_identifier(input.application_id, "applicationId", 128)?;
        let player_id = require_identifier(input.player_id, "playerId", 128)?;
        let company_id = require_identifier(input.company_id, "companyId", 128)?;
        let instrument_id = require_identifier(input.instrument_id, "instrumentId", 128)?;
        require_java_long(input.submitted_day, "submittedDay")?;
        if input.policy_id != policy.policy_id() || input.policy_version != policy.version() {
            return Err(IpoError::new(
                IpoErrorCodeV1::UnsupportedPolicy,
                "IPO application must use the exact ipo-backing-v1 policy",
            ));
        }
        if input.disclosure.company_id() != company_id {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidInput,
                "IPO disclosure company does not match the application company",
            ));
        }
        if input.submitted_day < input.disclosure.as_of_day() {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidInput,
                "IPO submission cannot predate its disclosure",
            ));
        }
        let mut submission = Self {
            application_id,
            player_id,
            company_id,
            instrument_id,
            policy,
            submitted_day: input.submitted_day,
            disclosure: input.disclosure,
            submission_hash: String::new(),
        };
        submission.submission_hash = submission.compute_hash()?;
        Ok(submission)
    }

    /// 返回申请身份。
    #[must_use]
    pub fn application_id(&self) -> &str {
        &self.application_id
    }

    /// 返回玩家身份。
    #[must_use]
    pub fn player_id(&self) -> &str {
        &self.player_id
    }

    /// 返回公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回发行政策。
    #[must_use]
    pub const fn policy(&self) -> IpoPolicyV1 {
        self.policy
    }

    /// 返回申请日。
    #[must_use]
    pub const fn submitted_day(&self) -> u64 {
        self.submitted_day
    }

    /// 返回已校验披露。
    #[must_use]
    pub const fn disclosure(&self) -> &IpoDisclosureV1 {
        &self.disclosure
    }

    /// 返回规范申请哈希。
    #[must_use]
    pub fn submission_hash(&self) -> &str {
        &self.submission_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(SUBMISSION_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.application_id)?;
        hash_text(&mut writer, &self.player_id)?;
        hash_text(&mut writer, &self.company_id)?;
        hash_text(&mut writer, &self.instrument_id)?;
        hash_text(&mut writer, self.policy.policy_id())?;
        writer
            .unsigned_int("policyVersion", self.policy.version())
            .map_err(canonical_error)?;
        hash_long(&mut writer, self.submitted_day, "submittedDay")?;
        hash_text(&mut writer, self.disclosure.disclosure_hash())?;
        Ok(writer.finish_hex())
    }
}

/// 路演开始回执。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoRoadshowV1 {
    request_id: String,
    start_day: u64,
    end_day: u64,
    roadshow_hash: String,
}

impl IpoRoadshowV1 {
    fn new(request_id: String, start_day: u64, policy: IpoPolicyV1) -> Result<Self, IpoError> {
        let request_id = require_identifier(request_id, "roadshowRequestId", 128)?;
        require_java_long(start_day, "roadshowStartDay")?;
        let end_day = start_day
            .checked_add(policy.roadshow_days())
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "roadshow end day overflow",
                )
            })?;
        require_java_long(end_day, "roadshowEndDay")?;
        let mut roadshow = Self {
            request_id,
            start_day,
            end_day,
            roadshow_hash: String::new(),
        };
        roadshow.roadshow_hash = roadshow.compute_hash()?;
        Ok(roadshow)
    }

    /// 返回路演请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回路演开始日。
    #[must_use]
    pub const fn start_day(&self) -> u64 {
        self.start_day
    }

    /// 返回路演结束日；定价只能在该日发生。
    #[must_use]
    pub const fn end_day(&self) -> u64 {
        self.end_day
    }

    /// 返回路演规范哈希。
    #[must_use]
    pub fn roadshow_hash(&self) -> &str {
        &self.roadshow_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(ROADSHOW_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.request_id)?;
        hash_long(&mut writer, self.start_day, "startDay")?;
        hash_long(&mut writer, self.end_day, "endDay")?;
        Ok(writer.finish_hex())
    }
}

/// IPO 定价请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoPricingInputV1 {
    /// 幂等定价请求身份。
    pub request_id: String,
    /// 定价发生的游戏日，必须等于路演结束日。
    pub price_day: u64,
    /// 期望绑定的披露身份。
    pub disclosure_id: String,
    /// 期望绑定的披露哈希。
    pub disclosure_hash: String,
    /// 已批准的每股公允价值。
    pub approved_fair_price_per_share: Money,
    /// 发行前总股本。
    pub total_shares: u64,
    /// 公众流通比例。
    pub float_ppm: RatePpm,
}

/// 已冻结的 IPO 定价和 40%/30%/30% 净募集分配。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoPricingV1 {
    request_id: String,
    price_day: u64,
    disclosure_id: String,
    disclosure_hash: String,
    approved_fair_price_per_share: Money,
    issue_price_per_share: Money,
    total_shares: u64,
    public_float_shares: u64,
    float_ppm: RatePpm,
    gross_proceeds: Money,
    underwriting_fee: Money,
    net_proceeds: Money,
    founder_immediate: Money,
    tranche_90_amount: Money,
    tranche_180_amount: Money,
    pricing_hash: String,
}

impl IpoPricingV1 {
    fn new(
        input: IpoPricingInputV1,
        disclosure: &IpoDisclosureV1,
        roadshow_end_day: u64,
        policy: IpoPolicyV1,
    ) -> Result<Self, IpoError> {
        let request_id = require_identifier(input.request_id, "pricingRequestId", 128)?;
        let disclosure_id = require_identifier(input.disclosure_id, "disclosureId", 128)?;
        let disclosure_hash = require_hash(input.disclosure_hash, "disclosureHash")?;
        require_java_long(input.price_day, "priceDay")?;
        require_java_long(input.total_shares, "totalShares")?;
        if input.price_day != roadshow_end_day {
            return Err(IpoError::new(
                IpoErrorCodeV1::RoadshowNotComplete,
                "IPO pricing requires the exact roadshow end day",
            ));
        }
        if disclosure_id != disclosure.disclosure_id()
            || disclosure_hash != disclosure.disclosure_hash()
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::DisclosureMismatch,
                "IPO pricing disclosure does not match the application",
            ));
        }
        if input.approved_fair_price_per_share.minor_units() <= 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidPricing,
                "approved fair price per share must be positive",
            ));
        }
        if input.total_shares == 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidPricing,
                "total shares must be positive",
            ));
        }
        if input.float_ppm.ppm() < policy.minimum_float_ppm()
            || input.float_ppm.ppm() > policy.maximum_float_ppm()
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidFloatRatio,
                "public float ratio must be within 10 through 49 percent",
            ));
        }
        let discount_denominator = RATE_PPM_DENOMINATOR
            .checked_sub(i128::from(policy.discount_ppm()))
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "discount denominator overflow",
                )
            })?;
        let issue_price_raw = apply_ppm_round_half_up(
            input.approved_fair_price_per_share.minor_units(),
            discount_denominator,
            "issue price",
        )?;
        if issue_price_raw <= 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidPricing,
                "discounted issue price must remain positive",
            ));
        }
        let issue_price_per_share = Money::from_minor_units(issue_price_raw);
        let public_float_shares = round_half_up_u64(
            input.total_shares,
            u64::try_from(input.float_ppm.ppm()).map_err(|_| {
                IpoError::new(
                    IpoErrorCodeV1::InvalidFloatRatio,
                    "public float ratio must be non-negative",
                )
            })?,
            u64::try_from(RATE_PPM_DENOMINATOR).map_err(|_| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "rate denominator does not fit u64",
                )
            })?,
            "public float shares",
        )?;
        if public_float_shares == 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidPricing,
                "public float must contain at least one share",
            ));
        }
        let maximum_float_check = i128::from(public_float_shares)
            .checked_mul(RATE_PPM_DENOMINATOR)
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "public float ratio check overflow",
                )
            })?;
        let allowed_float_check = i128::from(input.total_shares)
            .checked_mul(i128::from(policy.maximum_float_ppm()))
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "allowed float ratio check overflow",
                )
            })?;
        if maximum_float_check > allowed_float_check {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidFloatRatio,
                "rounded public float exceeds the 49 percent control bound",
            ));
        }
        let gross_raw = i128::from(issue_price_raw)
            .checked_mul(i128::from(public_float_shares))
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "gross proceeds overflow",
                )
            })?;
        let gross_raw = i64::try_from(gross_raw).map_err(|_| {
            IpoError::new(
                IpoErrorCodeV1::ArithmeticOverflow,
                "gross proceeds exceed Money range",
            )
        })?;
        let underwriting_fee_raw = apply_ppm_ceil(
            gross_raw,
            i128::from(policy.underwriting_fee_ppm()),
            "underwriting fee",
        )?;
        if underwriting_fee_raw < 0 || underwriting_fee_raw >= gross_raw {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidPricing,
                "underwriting fee leaves no positive net proceeds",
            ));
        }
        let net_raw = gross_raw.checked_sub(underwriting_fee_raw).ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::ArithmeticOverflow,
                "net proceeds subtraction overflow",
            )
        })?;
        let founder_immediate_raw = apply_ppm_floor(
            net_raw,
            i128::from(policy.founder_immediate_ppm()),
            "founder immediate allocation",
        )?;
        let tranche_90_raw = apply_ppm_floor(
            net_raw,
            i128::from(policy.tranche_90_ppm()),
            "T90 allocation",
        )?;
        let tranche_180_raw = net_raw
            .checked_sub(founder_immediate_raw)
            .and_then(|value| value.checked_sub(tranche_90_raw))
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "T180 allocation overflow",
                )
            })?;
        if founder_immediate_raw <= 0 || tranche_90_raw <= 0 || tranche_180_raw <= 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidPricing,
                "net proceeds are too small for all three positive custody allocations",
            ));
        }
        let allocation_total = founder_immediate_raw
            .checked_add(tranche_90_raw)
            .and_then(|value| value.checked_add(tranche_180_raw))
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "allocation conservation overflow",
                )
            })?;
        if allocation_total != net_raw {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidPricing,
                "net proceeds allocation is not conserved",
            ));
        }
        let mut pricing = Self {
            request_id,
            price_day: input.price_day,
            disclosure_id,
            disclosure_hash,
            approved_fair_price_per_share: input.approved_fair_price_per_share,
            issue_price_per_share,
            total_shares: input.total_shares,
            public_float_shares,
            float_ppm: input.float_ppm,
            gross_proceeds: Money::from_minor_units(gross_raw),
            underwriting_fee: Money::from_minor_units(underwriting_fee_raw),
            net_proceeds: Money::from_minor_units(net_raw),
            founder_immediate: Money::from_minor_units(founder_immediate_raw),
            tranche_90_amount: Money::from_minor_units(tranche_90_raw),
            tranche_180_amount: Money::from_minor_units(tranche_180_raw),
            pricing_hash: String::new(),
        };
        pricing.pricing_hash = pricing.compute_hash()?;
        Ok(pricing)
    }

    /// 返回定价请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回定价日。
    #[must_use]
    pub const fn price_day(&self) -> u64 {
        self.price_day
    }

    /// 返回披露身份。
    #[must_use]
    pub fn disclosure_id(&self) -> &str {
        &self.disclosure_id
    }

    /// 返回披露哈希。
    #[must_use]
    pub fn disclosure_hash(&self) -> &str {
        &self.disclosure_hash
    }

    /// 返回已批准每股公允价值。
    #[must_use]
    pub const fn approved_fair_price_per_share(&self) -> Money {
        self.approved_fair_price_per_share
    }

    /// 返回折价后的每股发行价。
    #[must_use]
    pub const fn issue_price_per_share(&self) -> Money {
        self.issue_price_per_share
    }

    /// 返回发行前总股本。
    #[must_use]
    pub const fn total_shares(&self) -> u64 {
        self.total_shares
    }

    /// 返回公众流通股数。
    #[must_use]
    pub const fn public_float_shares(&self) -> u64 {
        self.public_float_shares
    }

    /// 返回公众流通比例。
    #[must_use]
    pub const fn float_ppm(&self) -> RatePpm {
        self.float_ppm
    }

    /// 返回毛募集。
    #[must_use]
    pub const fn gross_proceeds(&self) -> Money {
        self.gross_proceeds
    }

    /// 返回承销费。
    #[must_use]
    pub const fn underwriting_fee(&self) -> Money {
        self.underwriting_fee
    }

    /// 返回净募集。
    #[must_use]
    pub const fn net_proceeds(&self) -> Money {
        self.net_proceeds
    }

    /// 返回即时进入创始人可用资金的金额。
    #[must_use]
    pub const fn founder_immediate(&self) -> Money {
        self.founder_immediate
    }

    /// 返回 T90 托管金额。
    #[must_use]
    pub const fn tranche_90_amount(&self) -> Money {
        self.tranche_90_amount
    }

    /// 返回 T180 托管金额。
    #[must_use]
    pub const fn tranche_180_amount(&self) -> Money {
        self.tranche_180_amount
    }

    /// 返回规范定价哈希。
    #[must_use]
    pub fn pricing_hash(&self) -> &str {
        &self.pricing_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(PRICING_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.request_id)?;
        hash_long(&mut writer, self.price_day, "priceDay")?;
        hash_text(&mut writer, &self.disclosure_id)?;
        hash_text(&mut writer, &self.disclosure_hash)?;
        hash_money(
            &mut writer,
            "approvedFairPriceMinorUnits",
            self.approved_fair_price_per_share,
        )?;
        hash_money(
            &mut writer,
            "issuePriceMinorUnits",
            self.issue_price_per_share,
        )?;
        hash_long(&mut writer, self.total_shares, "totalShares")?;
        hash_long(&mut writer, self.public_float_shares, "publicFloatShares")?;
        hash_long(
            &mut writer,
            u64::try_from(self.float_ppm.ppm()).map_err(|_| {
                IpoError::new(IpoErrorCodeV1::InvalidPricing, "invalid float ratio")
            })?,
            "floatPpm",
        )?;
        hash_money(&mut writer, "grossProceedsMinorUnits", self.gross_proceeds)?;
        hash_money(
            &mut writer,
            "underwritingFeeMinorUnits",
            self.underwriting_fee,
        )?;
        hash_money(&mut writer, "netProceedsMinorUnits", self.net_proceeds)?;
        hash_money(
            &mut writer,
            "founderImmediateMinorUnits",
            self.founder_immediate,
        )?;
        hash_money(
            &mut writer,
            "tranche90AmountMinorUnits",
            self.tranche_90_amount,
        )?;
        hash_money(
            &mut writer,
            "tranche180AmountMinorUnits",
            self.tranche_180_amount,
        )?;
        Ok(writer.finish_hex())
    }
}

/// 现金意图类别。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum IpoCashIntentKindV1 {
    /// 挂牌时把 40% 净募集交给创始人钱包。
    FounderImmediate,
    /// T90 托管解禁。
    Tranche90,
    /// T180 托管解禁。
    Tranche180,
}

impl IpoCashIntentKindV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::FounderImmediate => "FOUNDER_IMMEDIATE",
            Self::Tranche90 => "TRANCHE_90",
            Self::Tranche180 => "TRANCHE_180",
        }
    }
}

/// 现金意图资金来源语义；不是第二套账本科目。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum IpoCashSourceV1 {
    /// 公众认购毛募集在扣除承销费后的清算来源。
    SubscriptionProceeds,
    /// 公司受限托管。
    CompanyEscrow,
}

impl IpoCashSourceV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::SubscriptionProceeds => "SUBSCRIPTION_PROCEEDS",
            Self::CompanyEscrow => "COMPANY_ESCROW",
        }
    }
}

/// 现金意图目标语义；当前只允许创始人舰队钱包。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum IpoCashDestinationV1 {
    /// 创始人舰队钱包。
    FounderFleetWallet,
}

impl IpoCashDestinationV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        "FOUNDER_FLEET_WALLET"
    }
}

/// 应用层可执行的现金转移意图。
///
/// 本值只声明来源、去向、金额和幂等键；不表示资金已经移动，也不允许直接修改账本余额。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoCashIntentV1 {
    intent_id: String,
    claim_id: String,
    action_id: String,
    kind: IpoCashIntentKindV1,
    source: IpoCashSourceV1,
    destination: IpoCashDestinationV1,
    amount: Money,
    created_day: u64,
    intent_hash: String,
}

impl IpoCashIntentV1 {
    fn founder_immediate(
        application_id: &str,
        plan_id: &str,
        action_id: &str,
        amount: Money,
        created_day: u64,
    ) -> Result<Self, IpoError> {
        Self::new(
            application_id,
            plan_id,
            action_id,
            IpoCashIntentKindV1::FounderImmediate,
            IpoCashSourceV1::SubscriptionProceeds,
            amount,
            created_day,
        )
    }

    fn tranche_release(
        application_id: &str,
        plan_id: &str,
        action_id: &str,
        kind: IpoCashIntentKindV1,
        amount: Money,
        created_day: u64,
    ) -> Result<Self, IpoError> {
        Self::new(
            application_id,
            plan_id,
            action_id,
            kind,
            IpoCashSourceV1::CompanyEscrow,
            amount,
            created_day,
        )
    }

    fn new(
        application_id: &str,
        plan_id: &str,
        action_id: &str,
        kind: IpoCashIntentKindV1,
        source: IpoCashSourceV1,
        amount: Money,
        created_day: u64,
    ) -> Result<Self, IpoError> {
        require_java_long(created_day, "intentCreatedDay")?;
        if amount.minor_units() <= 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidIntent,
                "IPO cash intent amount must be positive",
            ));
        }
        let intent_id = stable_id(
            "ipo-intent",
            &[application_id, plan_id, kind.persisted_name()],
            INTENT_HASH_DOMAIN,
        )?;
        let claim_id = stable_id(
            "ipo-claim",
            &[application_id, plan_id, cash_intent_claim_name(kind)],
            INTENT_HASH_DOMAIN,
        )?;
        let mut intent = Self {
            intent_id,
            claim_id,
            action_id: require_identifier(action_id.to_owned(), "actionId", 128)?,
            kind,
            source,
            destination: IpoCashDestinationV1::FounderFleetWallet,
            amount,
            created_day,
            intent_hash: String::new(),
        };
        intent.intent_hash = intent.compute_hash()?;
        Ok(intent)
    }

    /// 返回稳定现金意图身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }

    /// 返回稳定 claim 身份。
    #[must_use]
    pub fn claim_id(&self) -> &str {
        &self.claim_id
    }

    /// 返回所属公司行动身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

    /// 返回现金意图类别。
    #[must_use]
    pub const fn kind(&self) -> IpoCashIntentKindV1 {
        self.kind
    }

    /// 返回来源语义。
    #[must_use]
    pub const fn source(&self) -> IpoCashSourceV1 {
        self.source
    }

    /// 返回目标语义。
    #[must_use]
    pub const fn destination(&self) -> IpoCashDestinationV1 {
        self.destination
    }

    /// 返回意图金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 返回意图创建游戏日。
    #[must_use]
    pub const fn created_day(&self) -> u64 {
        self.created_day
    }

    /// 返回规范意图哈希。
    #[must_use]
    pub fn intent_hash(&self) -> &str {
        &self.intent_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(INTENT_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.intent_id)?;
        hash_text(&mut writer, &self.claim_id)?;
        hash_text(&mut writer, &self.action_id)?;
        hash_text(&mut writer, self.kind.persisted_name())?;
        hash_text(&mut writer, self.source.persisted_name())?;
        hash_text(&mut writer, self.destination.persisted_name())?;
        hash_money(&mut writer, "amountMinorUnits", self.amount)?;
        hash_long(&mut writer, self.created_day, "createdDay")?;
        Ok(writer.finish_hex())
    }
}

/// 已冻结挂牌计划。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoListingPlanV1 {
    plan_id: String,
    action_id: String,
    application_id: String,
    company_id: String,
    instrument_id: String,
    policy: IpoPolicyV1,
    pricing: IpoPricingV1,
    founder_immediate_intent: IpoCashIntentV1,
    plan_hash: String,
}

impl IpoListingPlanV1 {
    fn new(
        application_id: &str,
        company_id: &str,
        instrument_id: &str,
        policy: IpoPolicyV1,
        pricing: IpoPricingV1,
    ) -> Result<Self, IpoError> {
        let plan_id = stable_id(
            "ipo-plan",
            &[application_id, company_id, pricing.pricing_hash()],
            PLAN_HASH_DOMAIN,
        )?;
        let action_id = plan_id
            .strip_prefix("ipo-plan-")
            .map(|suffix| format!("ipo-action-{suffix}"))
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::InvalidInput,
                    "generated IPO plan id has an invalid prefix",
                )
            })?;
        let founder_immediate_intent = IpoCashIntentV1::founder_immediate(
            application_id,
            &plan_id,
            &action_id,
            pricing.founder_immediate(),
            pricing.price_day(),
        )?;
        let mut plan = Self {
            plan_id,
            action_id,
            application_id: application_id.to_owned(),
            company_id: company_id.to_owned(),
            instrument_id: instrument_id.to_owned(),
            policy,
            pricing,
            founder_immediate_intent,
            plan_hash: String::new(),
        };
        plan.plan_hash = plan.compute_hash()?;
        Ok(plan)
    }

    /// 返回挂牌计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回公司行动身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

    /// 返回申请身份。
    #[must_use]
    pub fn application_id(&self) -> &str {
        &self.application_id
    }

    /// 返回公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回挂牌政策。
    #[must_use]
    pub const fn policy(&self) -> IpoPolicyV1 {
        self.policy
    }

    /// 返回已冻结定价。
    #[must_use]
    pub const fn pricing(&self) -> &IpoPricingV1 {
        &self.pricing
    }

    /// 返回创始人即时到账现金意图。
    #[must_use]
    pub const fn founder_immediate_intent(&self) -> &IpoCashIntentV1 {
        &self.founder_immediate_intent
    }

    /// 返回挂牌计划规范哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(PLAN_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.plan_id)?;
        hash_text(&mut writer, &self.action_id)?;
        hash_text(&mut writer, &self.application_id)?;
        hash_text(&mut writer, &self.company_id)?;
        hash_text(&mut writer, &self.instrument_id)?;
        hash_text(&mut writer, self.policy.policy_id())?;
        writer
            .unsigned_int("policyVersion", self.policy.version())
            .map_err(canonical_error)?;
        hash_text(&mut writer, self.pricing.pricing_hash())?;
        hash_text(&mut writer, self.founder_immediate_intent.intent_hash())?;
        Ok(writer.finish_hex())
    }
}

/// 托管批次。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum IpoTrancheKindV1 {
    /// 挂牌后第 90 日解禁。
    Day90,
    /// 挂牌后第 180 日解禁。
    Day180,
}

impl IpoTrancheKindV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Day90 => "T90",
            Self::Day180 => "T180",
        }
    }
}

/// 托管批次状态。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum IpoTrancheStatusV1 {
    /// 尚未生成解禁意图。
    Locked,
    /// 已生成可执行意图，金额处于预留状态。
    ReleasePrepared,
    /// 应用层已确认外部到账。
    Released,
}

impl IpoTrancheStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Locked => "LOCKED",
            Self::ReleasePrepared => "RELEASE_PREPARED",
            Self::Released => "RELEASED",
        }
    }
}

/// 托管批次不可变条款。
#[derive(Clone, Debug, Eq, PartialEq)]
struct IpoTranchePlanV1 {
    kind: IpoTrancheKindV1,
    offset_days: u64,
    amount: Money,
    claim_id: String,
}

impl IpoTranchePlanV1 {
    fn new(
        kind: IpoTrancheKindV1,
        offset_days: u64,
        amount: Money,
        application_id: &str,
        plan_id: &str,
    ) -> Result<Self, IpoError> {
        require_java_long(offset_days, "trancheOffsetDays")?;
        if amount.minor_units() <= 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidEscrow,
                "tranche amount must be positive",
            ));
        }
        let claim_id = stable_id(
            "ipo-claim",
            &[application_id, plan_id, tranche_claim_name(kind)],
            INTENT_HASH_DOMAIN,
        )?;
        Ok(Self {
            kind,
            offset_days,
            amount,
            claim_id,
        })
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(TRANCHE_PLAN_HASH_DOMAIN)?;
        hash_text(&mut writer, self.kind.persisted_name())?;
        hash_long(&mut writer, self.offset_days, "offsetDays")?;
        hash_money(&mut writer, "amountMinorUnits", self.amount)?;
        hash_text(&mut writer, &self.claim_id)?;
        Ok(writer.finish_hex())
    }
}

/// 单项托管批次可执行状态。
#[derive(Clone, Debug, Eq, PartialEq)]
struct IpoEscrowTrancheV1 {
    plan: IpoTranchePlanV1,
    status: IpoTrancheStatusV1,
    release_request_id: Option<String>,
    release_evidence_hash: Option<String>,
    intent: Option<IpoCashIntentV1>,
    applied_day: Option<u64>,
}

impl IpoEscrowTrancheV1 {
    fn new(plan: IpoTranchePlanV1) -> Self {
        Self {
            plan,
            status: IpoTrancheStatusV1::Locked,
            release_request_id: None,
            release_evidence_hash: None,
            intent: None,
            applied_day: None,
        }
    }

    fn validate(&self) -> Result<(), IpoError> {
        match self.status {
            IpoTrancheStatusV1::Locked => {
                if self.release_request_id.is_some()
                    || self.release_evidence_hash.is_some()
                    || self.intent.is_some()
                    || self.applied_day.is_some()
                {
                    return Err(IpoError::new(
                        IpoErrorCodeV1::CorruptedSnapshot,
                        "locked tranche contains release state",
                    ));
                }
            }
            IpoTrancheStatusV1::ReleasePrepared => {
                if self.release_request_id.is_none()
                    || self.release_evidence_hash.is_none()
                    || self.intent.is_none()
                    || self.applied_day.is_some()
                {
                    return Err(IpoError::new(
                        IpoErrorCodeV1::CorruptedSnapshot,
                        "prepared tranche is incomplete",
                    ));
                }
            }
            IpoTrancheStatusV1::Released => {
                if self.release_request_id.is_none()
                    || self.release_evidence_hash.is_none()
                    || self.intent.is_none()
                    || self.applied_day.is_none()
                {
                    return Err(IpoError::new(
                        IpoErrorCodeV1::CorruptedSnapshot,
                        "released tranche is incomplete",
                    ));
                }
            }
        }
        if let Some(intent) = &self.intent {
            if intent.amount() != self.plan.amount
                || intent.kind()
                    != match self.plan.kind {
                        IpoTrancheKindV1::Day90 => IpoCashIntentKindV1::Tranche90,
                        IpoTrancheKindV1::Day180 => IpoCashIntentKindV1::Tranche180,
                    }
                || intent.source() != IpoCashSourceV1::CompanyEscrow
                || intent.claim_id() != self.plan.claim_id
                || intent.compute_hash()? != intent.intent_hash()
            {
                return Err(IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "tranche intent does not close over its plan",
                ));
            }
        }
        Ok(())
    }
}

/// 60% 净募集托管计划及两期解禁状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoEscrowScheduleV1 {
    application_id: String,
    plan_id: String,
    initial_balance: Money,
    released_total: Money,
    tranche_90: IpoEscrowTrancheV1,
    tranche_180: IpoEscrowTrancheV1,
    schedule_hash: String,
}

impl IpoEscrowScheduleV1 {
    fn new(plan: &IpoListingPlanV1, application_id: &str) -> Result<Self, IpoError> {
        let tranche_90 = IpoEscrowTrancheV1::new(IpoTranchePlanV1::new(
            IpoTrancheKindV1::Day90,
            plan.policy().tranche_90_day_offset(),
            plan.pricing().tranche_90_amount(),
            application_id,
            plan.plan_id(),
        )?);
        let tranche_180 = IpoEscrowTrancheV1::new(IpoTranchePlanV1::new(
            IpoTrancheKindV1::Day180,
            plan.policy().tranche_180_day_offset(),
            plan.pricing().tranche_180_amount(),
            application_id,
            plan.plan_id(),
        )?);
        let initial_balance = plan
            .pricing()
            .tranche_90_amount()
            .checked_add(plan.pricing().tranche_180_amount())
            .map_err(|error| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    format!("escrow initial balance overflow: {error}"),
                )
            })?;
        let mut schedule = Self {
            application_id: application_id.to_owned(),
            plan_id: plan.plan_id().to_owned(),
            initial_balance,
            released_total: Money::zero(),
            tranche_90,
            tranche_180,
            schedule_hash: String::new(),
        };
        schedule.schedule_hash = schedule.compute_hash()?;
        Ok(schedule)
    }

    /// 返回托管初始余额。
    #[must_use]
    pub const fn initial_balance(&self) -> Money {
        self.initial_balance
    }

    /// 返回已经确认到账的解禁总额。
    #[must_use]
    pub const fn released_total(&self) -> Money {
        self.released_total
    }

    /// 返回仍被托管、扣除已准备解禁金额后的可预留余额。
    pub fn available_balance(&self) -> Result<Money, IpoError> {
        let held = self
            .initial_balance
            .minor_units()
            .checked_sub(self.released_total.minor_units())
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "escrow held balance subtraction overflow",
                )
            })?;
        let prepared = self
            .tranches()
            .filter(|tranche| tranche.status == IpoTrancheStatusV1::ReleasePrepared)
            .filter_map(|tranche| tranche.intent.as_ref())
            .map(|intent| intent.amount().minor_units())
            .try_fold(0_i64, |total, amount| total.checked_add(amount))
            .ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    "prepared escrow balance addition overflow",
                )
            })?;
        let available = held.checked_sub(prepared).ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::InvalidEscrow,
                "prepared releases exceed the held escrow balance",
            )
        })?;
        if available < 0 {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidEscrow,
                "escrow available balance cannot be negative",
            ));
        }
        Ok(Money::from_minor_units(available))
    }

    /// 返回 T90 状态。
    #[must_use]
    pub const fn tranche_90_status(&self) -> IpoTrancheStatusV1 {
        self.tranche_90.status
    }

    /// 返回 T180 状态。
    #[must_use]
    pub const fn tranche_180_status(&self) -> IpoTrancheStatusV1 {
        self.tranche_180.status
    }

    /// 返回指定批次的到期游戏日。
    pub fn due_day(&self, listing_day: u64, kind: IpoTrancheKindV1) -> Result<u64, IpoError> {
        let offset = self.tranche(kind).plan.offset_days;
        let due_day = listing_day.checked_add(offset).ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::ArithmeticOverflow,
                "tranche due day overflow",
            )
        })?;
        require_java_long(due_day, "trancheDueDay")?;
        Ok(due_day)
    }

    /// 返回托管计划规范哈希。
    #[must_use]
    pub fn schedule_hash(&self) -> &str {
        &self.schedule_hash
    }

    fn tranches(&self) -> impl Iterator<Item = &IpoEscrowTrancheV1> {
        [&self.tranche_90, &self.tranche_180].into_iter()
    }

    fn tranche(&self, kind: IpoTrancheKindV1) -> &IpoEscrowTrancheV1 {
        match kind {
            IpoTrancheKindV1::Day90 => &self.tranche_90,
            IpoTrancheKindV1::Day180 => &self.tranche_180,
        }
    }

    fn tranche_mut(&mut self, kind: IpoTrancheKindV1) -> &mut IpoEscrowTrancheV1 {
        match kind {
            IpoTrancheKindV1::Day90 => &mut self.tranche_90,
            IpoTrancheKindV1::Day180 => &mut self.tranche_180,
        }
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(ESCROW_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.application_id)?;
        hash_text(&mut writer, &self.plan_id)?;
        hash_money(
            &mut writer,
            "initialBalanceMinorUnits",
            self.initial_balance,
        )?;
        hash_money(&mut writer, "releasedTotalMinorUnits", self.released_total)?;
        for tranche in self.tranches() {
            hash_text(&mut writer, tranche.plan.compute_hash()?.as_str())?;
            hash_text(&mut writer, tranche.status.persisted_name())?;
            hash_optional_text(
                &mut writer,
                "releaseRequestId",
                tranche.release_request_id.as_deref(),
            )?;
            hash_optional_text(
                &mut writer,
                "releaseEvidenceHash",
                tranche.release_evidence_hash.as_deref(),
            )?;
            hash_optional_text(
                &mut writer,
                "releaseIntentHash",
                tranche.intent.as_ref().map(IpoCashIntentV1::intent_hash),
            )?;
            hash_optional_long(&mut writer, "appliedDay", tranche.applied_day)?;
        }
        Ok(writer.finish_hex())
    }

    fn rehash(&mut self) -> Result<(), IpoError> {
        self.schedule_hash = self.compute_hash()?;
        Ok(())
    }

    fn validate(&self, plan: &IpoListingPlanV1) -> Result<(), IpoError> {
        if self.application_id != plan.application_id()
            || self.plan_id != plan.plan_id()
            || self.tranche_90.plan.kind != IpoTrancheKindV1::Day90
            || self.tranche_180.plan.kind != IpoTrancheKindV1::Day180
            || self.tranche_90.plan.amount != plan.pricing().tranche_90_amount()
            || self.tranche_180.plan.amount != plan.pricing().tranche_180_amount()
            || self.tranche_90.plan.offset_days != plan.policy().tranche_90_day_offset()
            || self.tranche_180.plan.offset_days != plan.policy().tranche_180_day_offset()
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "escrow schedule does not match its listing plan",
            ));
        }
        let expected_initial = plan
            .pricing()
            .tranche_90_amount()
            .checked_add(plan.pricing().tranche_180_amount())
            .map_err(|error| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    format!("escrow validation overflow: {error}"),
                )
            })?;
        if self.initial_balance != expected_initial
            || self.released_total.minor_units() < 0
            || self.released_total.minor_units() > self.initial_balance.minor_units()
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "escrow balance invariants are invalid",
            ));
        }
        self.tranche_90.validate()?;
        self.tranche_180.validate()?;
        let released_sum = self
            .tranches()
            .filter(|tranche| tranche.status == IpoTrancheStatusV1::Released)
            .filter_map(|tranche| tranche.intent.as_ref())
            .map(|intent| i128::from(intent.amount().minor_units()))
            .sum::<i128>();
        if released_sum != i128::from(self.released_total.minor_units())
            || self.compute_hash()? != self.schedule_hash
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "escrow released total or hash is invalid",
            ));
        }
        Ok(())
    }
}

/// 一次性玩家 IPO 候选生命周期。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum IpoApplicationStatusV1 {
    /// 已提交，尚未开始路演。
    Candidate,
    /// 正在 30 日路演窗口内。
    Roadshow,
    /// 已完成定价并生成待执行挂牌计划。
    ListingPrepared,
    /// 应用层已确认挂牌和即时到账。
    Listed,
    /// 挂牌前失败或由玩家取消。
    Cancelled,
    /// 候选未在窗口内推进并自然到期。
    Expired,
}

impl IpoApplicationStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Candidate => "CANDIDATE",
            Self::Roadshow => "ROADSHOW",
            Self::ListingPrepared => "LISTING_PREPARED",
            Self::Listed => "LISTED",
            Self::Cancelled => "CANCELLED",
            Self::Expired => "EXPIRED",
        }
    }
}

/// 可重放状态转换结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum IpoTransitionStatusV1 {
    /// 本次调用改变了领域状态。
    Applied,
    /// 同一业务请求已经处理，本次返回原结果。
    Replayed,
}

/// 路演开始结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoRoadshowResultV1 {
    status: IpoTransitionStatusV1,
    roadshow: IpoRoadshowV1,
}

impl IpoRoadshowResultV1 {
    /// 返回转换状态。
    #[must_use]
    pub const fn status(&self) -> IpoTransitionStatusV1 {
        self.status
    }

    /// 返回已冻结路演。
    #[must_use]
    pub const fn roadshow(&self) -> &IpoRoadshowV1 {
        &self.roadshow
    }
}

/// IPO 定价结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoPricingResultV1 {
    status: IpoTransitionStatusV1,
    plan: IpoListingPlanV1,
}

impl IpoPricingResultV1 {
    /// 返回转换状态。
    #[must_use]
    pub const fn status(&self) -> IpoTransitionStatusV1 {
        self.status
    }

    /// 返回待挂牌计划。
    #[must_use]
    pub const fn plan(&self) -> &IpoListingPlanV1 {
        &self.plan
    }
}

/// 挂牌前取消原因。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum IpoCancellationReasonV1 {
    /// 玩家主动取消。
    PlayerRequested,
    /// 资产覆盖或披露不再满足要求。
    AssetBackingFailed,
    /// 定价被拒绝或失效。
    PricingRejected,
    /// 外部应用层报告失败，且尚未发生资金副作用。
    ApplicationFailed,
}

impl IpoCancellationReasonV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::PlayerRequested => "PLAYER_REQUESTED",
            Self::AssetBackingFailed => "ASSET_BACKING_FAILED",
            Self::PricingRejected => "PRICING_REJECTED",
            Self::ApplicationFailed => "APPLICATION_FAILED",
        }
    }
}

/// 已持久化的挂牌前取消回执。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoCancellationV1 {
    request_id: String,
    game_day: u64,
    reason: IpoCancellationReasonV1,
    cancellation_hash: String,
}

impl IpoCancellationV1 {
    fn new(
        request_id: String,
        game_day: u64,
        reason: IpoCancellationReasonV1,
    ) -> Result<Self, IpoError> {
        let request_id = require_identifier(request_id, "cancellationRequestId", 128)?;
        require_java_long(game_day, "cancellationDay")?;
        let mut cancellation = Self {
            request_id,
            game_day,
            reason,
            cancellation_hash: String::new(),
        };
        cancellation.cancellation_hash = cancellation.compute_hash()?;
        Ok(cancellation)
    }

    /// 返回取消请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回取消游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回取消原因。
    #[must_use]
    pub const fn reason(&self) -> IpoCancellationReasonV1 {
        self.reason
    }

    /// 返回取消回执规范哈希。
    #[must_use]
    pub fn cancellation_hash(&self) -> &str {
        &self.cancellation_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(CANCELLATION_HASH_DOMAIN)?;
        hash_text(&mut writer, &self.request_id)?;
        hash_long(&mut writer, self.game_day, "gameDay")?;
        hash_text(&mut writer, self.reason.persisted_name())?;
        Ok(writer.finish_hex())
    }
}

/// 取消结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoCancellationResultV1 {
    status: IpoTransitionStatusV1,
    cancellation: IpoCancellationV1,
}

impl IpoCancellationResultV1 {
    /// 返回转换状态。
    #[must_use]
    pub const fn status(&self) -> IpoTransitionStatusV1 {
        self.status
    }

    /// 返回取消回执。
    #[must_use]
    pub const fn cancellation(&self) -> &IpoCancellationV1 {
        &self.cancellation
    }
}

/// 到期检查结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct IpoExpiryResultV1 {
    expired: bool,
    status: IpoApplicationStatusV1,
}

impl IpoExpiryResultV1 {
    /// 返回本次检查是否把候选转为到期。
    #[must_use]
    pub const fn expired(&self) -> bool {
        self.expired
    }

    /// 返回检查后的应用状态。
    #[must_use]
    pub const fn status(&self) -> IpoApplicationStatusV1 {
        self.status
    }
}

/// 托管解禁证据。
///
/// 证据由应用层从已提交披露、资产覆盖和 claim 投影生成；构造器只校验结构和独立范围。
/// 是否满足解禁仍由候选状态机统一判定，不能在 UI 内自行绕过。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoUnlockEvidenceV1 {
    request_id: String,
    game_day: u64,
    disclosure_id: String,
    disclosure_hash: String,
    asset_basis_hash: String,
    asset_coverage: RatePpm,
    material_events_open: bool,
    obligations_clear: bool,
    open_claim_count: u32,
    buyback_reserved: bool,
    evidence_hash: String,
}

impl IpoUnlockEvidenceV1 {
    /// 创建一份结构合法的解禁证据。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        request_id: String,
        game_day: u64,
        disclosure_id: String,
        disclosure_hash: String,
        asset_basis_hash: String,
        asset_coverage: RatePpm,
        material_events_open: bool,
        obligations_clear: bool,
        open_claim_count: u32,
        buyback_reserved: bool,
    ) -> Result<Self, IpoError> {
        let request_id = require_identifier(request_id, "unlockRequestId", 128)?;
        let disclosure_id = require_identifier(disclosure_id, "disclosureId", 128)?;
        let disclosure_hash = require_hash(disclosure_hash, "disclosureHash")?;
        let asset_basis_hash = require_hash(asset_basis_hash, "assetBasisHash")?;
        require_java_long(game_day, "unlockGameDay")?;
        require_java_int(open_claim_count, "openClaimCount")?;
        let mut evidence = Self {
            request_id,
            game_day,
            disclosure_id,
            disclosure_hash,
            asset_basis_hash,
            asset_coverage,
            material_events_open,
            obligations_clear,
            open_claim_count,
            buyback_reserved,
            evidence_hash: String::new(),
        };
        evidence.evidence_hash = evidence.compute_hash()?;
        Ok(evidence)
    }

    /// 返回解禁请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回证据游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回披露身份。
    #[must_use]
    pub fn disclosure_id(&self) -> &str {
        &self.disclosure_id
    }

    /// 返回披露哈希。
    #[must_use]
    pub fn disclosure_hash(&self) -> &str {
        &self.disclosure_hash
    }

    /// 返回资产基准哈希。
    #[must_use]
    pub fn asset_basis_hash(&self) -> &str {
        &self.asset_basis_hash
    }

    /// 返回资产覆盖。
    #[must_use]
    pub const fn asset_coverage(&self) -> RatePpm {
        self.asset_coverage
    }

    /// 返回是否存在开放重大事件。
    #[must_use]
    pub const fn material_events_open(&self) -> bool {
        self.material_events_open
    }

    /// 返回既有义务是否清零。
    #[must_use]
    pub const fn obligations_clear(&self) -> bool {
        self.obligations_clear
    }

    /// 返回开放 claim 数量。
    #[must_use]
    pub const fn open_claim_count(&self) -> u32 {
        self.open_claim_count
    }

    /// 返回是否存在回购预留。
    #[must_use]
    pub const fn buyback_reserved(&self) -> bool {
        self.buyback_reserved
    }

    /// 返回证据规范哈希。
    #[must_use]
    pub fn evidence_hash(&self) -> &str {
        &self.evidence_hash
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer("SXB_IPO_UNLOCK_EVIDENCE_V1")?;
        hash_text(&mut writer, &self.request_id)?;
        hash_long(&mut writer, self.game_day, "gameDay")?;
        hash_text(&mut writer, &self.disclosure_id)?;
        hash_text(&mut writer, &self.disclosure_hash)?;
        hash_text(&mut writer, &self.asset_basis_hash)?;
        hash_long(
            &mut writer,
            u64::try_from(self.asset_coverage.ppm()).map_err(|_| {
                IpoError::new(
                    IpoErrorCodeV1::InvalidUnlockEvidence,
                    "asset coverage must be non-negative",
                )
            })?,
            "assetCoveragePpm",
        )?;
        hash_bool(&mut writer, "materialEventsOpen", self.material_events_open)?;
        hash_bool(&mut writer, "obligationsClear", self.obligations_clear)?;
        writer
            .unsigned_int("openClaimCount", self.open_claim_count)
            .map_err(canonical_error)?;
        hash_bool(&mut writer, "buybackReserved", self.buyback_reserved)?;
        Ok(writer.finish_hex())
    }
}

/// 阻止托管解禁的稳定原因。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum IpoUnlockBlockerV1 {
    /// 证据绑定了不同的披露。
    DisclosureMismatch,
    /// 证据绑定了不同的资产基准。
    AssetBasisMismatch,
    /// 存在开放重大事件。
    MaterialEventsOpen,
    /// 资产覆盖低于 75%。
    AssetCoverageBelowThreshold,
    /// 既有义务尚未清零。
    OutstandingObligations,
    /// 存在开放 claim。
    OpenClaims,
    /// 存在回购预留；当前阶段不会创建，但恢复必须识别并阻塞。
    BuybackReserved,
    /// 其他托管批次已经预留后余额不足。
    EscrowBalanceUnavailable,
}

impl IpoUnlockBlockerV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::DisclosureMismatch => "DISCLOSURE_MISMATCH",
            Self::AssetBasisMismatch => "ASSET_BASIS_MISMATCH",
            Self::MaterialEventsOpen => "MATERIAL_EVENTS_OPEN",
            Self::AssetCoverageBelowThreshold => "ASSET_COVERAGE_BELOW_THRESHOLD",
            Self::OutstandingObligations => "OUTSTANDING_OBLIGATIONS",
            Self::OpenClaims => "OPEN_CLAIMS",
            Self::BuybackReserved => "BUYBACK_RESERVED",
            Self::EscrowBalanceUnavailable => "ESCROW_BALANCE_UNAVAILABLE",
        }
    }
}

/// 托管解禁请求结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum IpoReleaseRequestResultV1 {
    /// 已生成新的可执行现金意图。
    Prepared {
        /// 应用层待执行意图。
        intent: IpoCashIntentV1,
    },
    /// 同一证据已生成过意图，返回原值。
    Replayed {
        /// 应用层应复用的原意图。
        intent: IpoCashIntentV1,
    },
    /// 批次此前已经确认到账。
    AlreadyReleased {
        /// 原解禁意图。
        intent: IpoCashIntentV1,
        /// 确认到账游戏日。
        applied_day: u64,
    },
    /// 已到日期，但证据或余额不满足要求。
    Blocked {
        /// 按稳定顺序返回的全部阻塞原因。
        blockers: Vec<IpoUnlockBlockerV1>,
    },
    /// 尚未到解禁日。
    NotDue {
        /// 批次最早可领取日。
        due_day: u64,
    },
    /// 应用已在挂牌前取消。
    Cancelled,
    /// 应用候选已自然到期。
    Expired,
}

/// 挂牌结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoListingResultV1 {
    status: IpoTransitionStatusV1,
}

impl IpoListingResultV1 {
    /// 返回转换状态。
    #[must_use]
    pub const fn status(&self) -> IpoTransitionStatusV1 {
        self.status
    }
}

/// 托管解禁确认结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoReleaseAcknowledgementResultV1 {
    status: IpoTransitionStatusV1,
}

impl IpoReleaseAcknowledgementResultV1 {
    /// 返回转换状态。
    #[must_use]
    pub const fn status(&self) -> IpoTransitionStatusV1 {
        self.status
    }
}

/// 一次性玩家 IPO 候选聚合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PlayerIpoApplicationV1 {
    submission: IpoApplicationSubmissionV1,
    status: IpoApplicationStatusV1,
    roadshow: Option<IpoRoadshowV1>,
    listing_plan: Option<IpoListingPlanV1>,
    listing_day: Option<u64>,
    listing_applied_amount: Option<Money>,
    escrow: Option<IpoEscrowScheduleV1>,
    cancellation: Option<IpoCancellationV1>,
    last_game_day: u64,
}

impl PlayerIpoApplicationV1 {
    /// 从已校验申请创建候选；是否允许该玩家或公司再次申请由 `IpoApplicationBookV1` 负责。
    #[must_use]
    pub fn new(submission: IpoApplicationSubmissionV1) -> Self {
        let last_game_day = submission.submitted_day();
        Self {
            submission,
            status: IpoApplicationStatusV1::Candidate,
            roadshow: None,
            listing_plan: None,
            listing_day: None,
            listing_applied_amount: None,
            escrow: None,
            cancellation: None,
            last_game_day,
        }
    }

    /// 返回不可变申请。
    #[must_use]
    pub const fn submission(&self) -> &IpoApplicationSubmissionV1 {
        &self.submission
    }

    /// 返回当前生命周期。
    #[must_use]
    pub const fn status(&self) -> IpoApplicationStatusV1 {
        self.status
    }

    /// 返回已开始路演。
    #[must_use]
    pub const fn roadshow(&self) -> Option<&IpoRoadshowV1> {
        self.roadshow.as_ref()
    }

    /// 返回待执行或已执行挂牌计划。
    #[must_use]
    pub const fn listing_plan(&self) -> Option<&IpoListingPlanV1> {
        self.listing_plan.as_ref()
    }

    /// 返回确认挂牌游戏日。
    #[must_use]
    pub const fn listing_day(&self) -> Option<u64> {
        self.listing_day
    }

    /// 返回确认即时到账金额。
    #[must_use]
    pub const fn listing_applied_amount(&self) -> Option<Money> {
        self.listing_applied_amount
    }

    /// 返回托管计划。
    #[must_use]
    pub const fn escrow(&self) -> Option<&IpoEscrowScheduleV1> {
        self.escrow.as_ref()
    }

    /// 返回挂牌前取消回执。
    #[must_use]
    pub const fn cancellation(&self) -> Option<&IpoCancellationV1> {
        self.cancellation.as_ref()
    }

    /// 返回最后观察到的游戏日。
    #[must_use]
    pub const fn last_game_day(&self) -> u64 {
        self.last_game_day
    }

    /// 推进游戏日并自动处理未开始候选或路演窗口的自然到期。
    pub fn advance_to_day(&mut self, game_day: u64) -> Result<IpoExpiryResultV1, IpoError> {
        self.expire_internal(game_day)
    }

    /// 开始 30 日路演；同一开始日重复调用返回原路演。
    pub fn begin_roadshow(
        &mut self,
        request_id: String,
        game_day: u64,
    ) -> Result<IpoRoadshowResultV1, IpoError> {
        self.expire_internal(game_day)?;
        if self.status == IpoApplicationStatusV1::Roadshow {
            let existing = self.roadshow.as_ref().ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "roadshow application is missing its roadshow",
                )
            })?;
            if existing.start_day() == game_day {
                return Ok(IpoRoadshowResultV1 {
                    status: IpoTransitionStatusV1::Replayed,
                    roadshow: existing.clone(),
                });
            }
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "roadshow has already started on another game day",
            ));
        }
        if self.status != IpoApplicationStatusV1::Candidate {
            return Err(invalid_transition(self.status, "begin roadshow"));
        }
        let roadshow = IpoRoadshowV1::new(request_id, game_day, self.submission.policy())?;
        self.status = IpoApplicationStatusV1::Roadshow;
        self.roadshow = Some(roadshow.clone());
        Ok(IpoRoadshowResultV1 {
            status: IpoTransitionStatusV1::Applied,
            roadshow,
        })
    }

    /// 在路演结束日完成披露绑定和定价，并生成待执行挂牌计划。
    pub fn price_and_prepare_listing(
        &mut self,
        input: IpoPricingInputV1,
    ) -> Result<IpoPricingResultV1, IpoError> {
        self.expire_internal(input.price_day)?;
        if self.status == IpoApplicationStatusV1::ListingPrepared {
            let plan = self.listing_plan.as_ref().ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "prepared application is missing its listing plan",
                )
            })?;
            if pricing_input_matches_plan(&input, plan) {
                return Ok(IpoPricingResultV1 {
                    status: IpoTransitionStatusV1::Replayed,
                    plan: plan.clone(),
                });
            }
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "listing plan already exists for a different pricing payload",
            ));
        }
        if self.status == IpoApplicationStatusV1::Expired {
            return Err(IpoError::new(
                IpoErrorCodeV1::ApplicationExpired,
                "expired IPO application cannot be priced",
            ));
        }
        if self.status != IpoApplicationStatusV1::Roadshow {
            return Err(invalid_transition(self.status, "price listing"));
        }
        let roadshow = self.roadshow.as_ref().ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "roadshow application is missing its roadshow",
            )
        })?;
        let pricing = IpoPricingV1::new(
            input,
            &self.submission.disclosure,
            roadshow.end_day(),
            self.submission.policy(),
        )?;
        let plan = IpoListingPlanV1::new(
            self.submission.application_id(),
            self.submission.company_id(),
            self.submission.instrument_id(),
            self.submission.policy(),
            pricing,
        )?;
        self.listing_plan = Some(plan.clone());
        self.status = IpoApplicationStatusV1::ListingPrepared;
        Ok(IpoPricingResultV1 {
            status: IpoTransitionStatusV1::Applied,
            plan,
        })
    }

    /// 在应用层持久化挂牌计划、提交账本并成功应用创始人即时到账后确认挂牌。
    ///
    /// 本方法只接受与计划完全一致的已观测金额；若同一计划重复确认则返回重放。
    pub fn acknowledge_listing(
        &mut self,
        plan_id: &str,
        game_day: u64,
        observed_founder_amount: Money,
    ) -> Result<IpoListingResultV1, IpoError> {
        self.observe_day(game_day)?;
        if self.status == IpoApplicationStatusV1::Listed {
            let plan = self.listing_plan.as_ref().ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "listed application is missing its plan",
                )
            })?;
            if plan.plan_id() == plan_id
                && self.listing_applied_amount == Some(observed_founder_amount)
            {
                return Ok(IpoListingResultV1 {
                    status: IpoTransitionStatusV1::Replayed,
                });
            }
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "listed application confirmation differs from the frozen plan",
            ));
        }
        if self.status != IpoApplicationStatusV1::ListingPrepared {
            return Err(invalid_transition(self.status, "acknowledge listing"));
        }
        let plan = self.listing_plan.as_ref().ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "prepared application is missing its plan",
            )
        })?;
        if plan.plan_id() != plan_id
            || observed_founder_amount != plan.founder_immediate_intent().amount()
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "listing acknowledgement does not match the prepared plan",
            ));
        }
        if game_day < plan.pricing().price_day() {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidDate,
                "listing acknowledgement cannot predate pricing",
            ));
        }
        let escrow = IpoEscrowScheduleV1::new(plan, self.submission.application_id())?;
        self.listing_day = Some(game_day);
        self.listing_applied_amount = Some(observed_founder_amount);
        self.escrow = Some(escrow);
        self.status = IpoApplicationStatusV1::Listed;
        Ok(IpoListingResultV1 {
            status: IpoTransitionStatusV1::Applied,
        })
    }

    /// 请求领取一个已到期托管批次。
    ///
    /// 到期前返回 `NotDue`；到期后只有披露、覆盖、义务、claim 和托管余额全部满足时才生成意图。
    pub fn request_tranche_release(
        &mut self,
        kind: IpoTrancheKindV1,
        evidence: IpoUnlockEvidenceV1,
    ) -> Result<IpoReleaseRequestResultV1, IpoError> {
        self.observe_day(evidence.game_day())?;
        if self.status == IpoApplicationStatusV1::Cancelled {
            return Ok(IpoReleaseRequestResultV1::Cancelled);
        }
        if self.status == IpoApplicationStatusV1::Expired {
            return Ok(IpoReleaseRequestResultV1::Expired);
        }
        if self.status != IpoApplicationStatusV1::Listed {
            return Err(invalid_transition(self.status, "request tranche release"));
        }
        let listing_day = self.listing_day.ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "listed application is missing its listing day",
            )
        })?;
        let plan = self.listing_plan.as_ref().ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "listed application is missing its plan",
            )
        })?;
        let escrow = self.escrow.as_mut().ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "listed application is missing its escrow",
            )
        })?;
        let due_day = escrow.due_day(listing_day, kind)?;
        if evidence.game_day() < due_day {
            return Ok(IpoReleaseRequestResultV1::NotDue { due_day });
        }
        let tranche = escrow.tranche(kind);
        if tranche.status == IpoTrancheStatusV1::Released {
            let intent = tranche.intent.clone().ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "released tranche is missing its intent",
                )
            })?;
            let applied_day = tranche.applied_day.ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "released tranche is missing its applied day",
                )
            })?;
            return Ok(IpoReleaseRequestResultV1::AlreadyReleased {
                intent,
                applied_day,
            });
        }
        if tranche.status == IpoTrancheStatusV1::ReleasePrepared {
            if tranche.release_evidence_hash.as_deref() == Some(evidence.evidence_hash()) {
                let intent = tranche.intent.clone().ok_or_else(|| {
                    IpoError::new(
                        IpoErrorCodeV1::CorruptedSnapshot,
                        "prepared tranche is missing its intent",
                    )
                })?;
                return Ok(IpoReleaseRequestResultV1::Replayed { intent });
            }
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "prepared tranche has different frozen unlock evidence",
            ));
        }
        let mut blockers = unlock_blockers(plan, self.submission.disclosure(), &evidence);
        if escrow.available_balance()? < tranche.plan.amount {
            blockers.insert(IpoUnlockBlockerV1::EscrowBalanceUnavailable);
        }
        if !blockers.is_empty() {
            return Ok(IpoReleaseRequestResultV1::Blocked {
                blockers: blockers.into_iter().collect(),
            });
        }
        let intent_kind = match kind {
            IpoTrancheKindV1::Day90 => IpoCashIntentKindV1::Tranche90,
            IpoTrancheKindV1::Day180 => IpoCashIntentKindV1::Tranche180,
        };
        let intent = IpoCashIntentV1::tranche_release(
            self.submission.application_id(),
            plan.plan_id(),
            plan.action_id(),
            intent_kind,
            tranche.plan.amount,
            evidence.game_day(),
        )?;
        let tranche = escrow.tranche_mut(kind);
        tranche.status = IpoTrancheStatusV1::ReleasePrepared;
        tranche.release_request_id = Some(evidence.request_id.clone());
        tranche.release_evidence_hash = Some(evidence.evidence_hash().to_owned());
        tranche.intent = Some(intent.clone());
        escrow.rehash()?;
        Ok(IpoReleaseRequestResultV1::Prepared { intent })
    }

    /// 在应用层确认托管解禁已实际到账后标记批次完成。
    pub fn acknowledge_tranche_release(
        &mut self,
        kind: IpoTrancheKindV1,
        intent_id: &str,
        game_day: u64,
        observed_amount: Money,
    ) -> Result<IpoReleaseAcknowledgementResultV1, IpoError> {
        self.observe_day(game_day)?;
        if self.status != IpoApplicationStatusV1::Listed {
            return Err(invalid_transition(
                self.status,
                "acknowledge tranche release",
            ));
        }
        let escrow = self.escrow.as_mut().ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "listed application is missing its escrow",
            )
        })?;
        let tranche = escrow.tranche_mut(kind);
        let intent = tranche.intent.as_ref().ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::InvalidState,
                "tranche release must be prepared before acknowledgement",
            )
        })?;
        if intent.intent_id() != intent_id || observed_amount != intent.amount() {
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "release acknowledgement differs from the prepared intent",
            ));
        }
        if tranche.status == IpoTrancheStatusV1::Released {
            return Ok(IpoReleaseAcknowledgementResultV1 {
                status: IpoTransitionStatusV1::Replayed,
            });
        }
        if tranche.status != IpoTrancheStatusV1::ReleasePrepared {
            return Err(invalid_tranche_transition(
                tranche.status,
                "acknowledge release",
            ));
        }
        if game_day < intent.created_day() {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidDate,
                "release acknowledgement cannot predate intent creation",
            ));
        }
        tranche.status = IpoTrancheStatusV1::Released;
        tranche.applied_day = Some(game_day);
        escrow.released_total =
            escrow
                .released_total
                .checked_add(observed_amount)
                .map_err(|error| {
                    IpoError::new(
                        IpoErrorCodeV1::ArithmeticOverflow,
                        format!("released total overflow: {error}"),
                    )
                })?;
        escrow.rehash()?;
        Ok(IpoReleaseAcknowledgementResultV1 {
            status: IpoTransitionStatusV1::Applied,
        })
    }

    /// 在挂牌确认前取消候选；同一请求和原因重复提交返回原回执。
    pub fn cancel(
        &mut self,
        request_id: String,
        game_day: u64,
        reason: IpoCancellationReasonV1,
    ) -> Result<IpoCancellationResultV1, IpoError> {
        self.observe_day(game_day)?;
        if self.status == IpoApplicationStatusV1::Cancelled {
            let cancellation = self.cancellation.as_ref().ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "cancelled application is missing its cancellation",
                )
            })?;
            if cancellation.request_id() == request_id && cancellation.reason() == reason {
                return Ok(IpoCancellationResultV1 {
                    status: IpoTransitionStatusV1::Replayed,
                    cancellation: cancellation.clone(),
                });
            }
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "application already has a different cancellation",
            ));
        }
        if self.status == IpoApplicationStatusV1::Listed {
            return Err(IpoError::new(
                IpoErrorCodeV1::InvalidState,
                "listed IPO cannot be cancelled; no follow-on action is in Stage 5",
            ));
        }
        if self.status == IpoApplicationStatusV1::Expired {
            return Err(IpoError::new(
                IpoErrorCodeV1::ApplicationExpired,
                "expired IPO application cannot be cancelled",
            ));
        }
        let cancellation = IpoCancellationV1::new(request_id, game_day, reason)?;
        self.status = IpoApplicationStatusV1::Cancelled;
        self.cancellation = Some(cancellation.clone());
        Ok(IpoCancellationResultV1 {
            status: IpoTransitionStatusV1::Applied,
            cancellation,
        })
    }

    /// 返回应用规范状态哈希。
    pub fn state_hash(&self) -> Result<String, IpoError> {
        self.compute_hash()
    }

    /// 导出纯领域恢复快照；不会触发钱包、账本或外部 I/O。
    pub fn snapshot(&self) -> Result<IpoApplicationSnapshotV1, IpoError> {
        Ok(IpoApplicationSnapshotV1 {
            submission: self.submission.clone(),
            status: self.status,
            roadshow: self.roadshow.clone(),
            listing_plan: self.listing_plan.clone(),
            listing_day: self.listing_day,
            listing_applied_amount: self.listing_applied_amount,
            escrow: self.escrow.clone(),
            cancellation: self.cancellation.clone(),
            last_game_day: self.last_game_day,
            state_hash: self.compute_hash()?,
        })
    }

    /// 从领域快照恢复并校验全部子哈希、状态组合和日期顺序。
    pub fn restore(snapshot: IpoApplicationSnapshotV1) -> Result<Self, IpoError> {
        validate_submission(&snapshot.submission)?;
        if let Some(roadshow) = &snapshot.roadshow {
            if roadshow.compute_hash()? != roadshow.roadshow_hash {
                return Err(IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "roadshow hash does not match snapshot payload",
                ));
            }
        }
        if let Some(plan) = &snapshot.listing_plan {
            if plan.compute_hash()? != plan.plan_hash {
                return Err(IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "listing plan hash does not match snapshot payload",
                ));
            }
        }
        if let Some(escrow) = &snapshot.escrow {
            let plan = snapshot.listing_plan.as_ref().ok_or_else(|| {
                IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "snapshot has escrow without a listing plan",
                )
            })?;
            escrow.validate(plan)?;
        }
        if let Some(cancellation) = &snapshot.cancellation {
            if cancellation.compute_hash()? != cancellation.cancellation_hash {
                return Err(IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    "cancellation hash does not match snapshot payload",
                ));
            }
        }
        validate_snapshot_shape(&snapshot)?;
        let application = Self {
            submission: snapshot.submission,
            status: snapshot.status,
            roadshow: snapshot.roadshow,
            listing_plan: snapshot.listing_plan,
            listing_day: snapshot.listing_day,
            listing_applied_amount: snapshot.listing_applied_amount,
            escrow: snapshot.escrow,
            cancellation: snapshot.cancellation,
            last_game_day: snapshot.last_game_day,
        };
        if application.compute_hash()? != snapshot.state_hash {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "application state hash does not match snapshot payload",
            ));
        }
        Ok(application)
    }

    fn observe_day(&mut self, game_day: u64) -> Result<(), IpoError> {
        require_java_long(game_day, "gameDay")?;
        if game_day < self.last_game_day {
            return Err(IpoError::new(
                IpoErrorCodeV1::DateRegression,
                "IPO game day cannot move backwards",
            ));
        }
        self.last_game_day = game_day;
        Ok(())
    }

    fn expire_internal(&mut self, game_day: u64) -> Result<IpoExpiryResultV1, IpoError> {
        self.observe_day(game_day)?;
        if self.status == IpoApplicationStatusV1::Candidate {
            let deadline = self
                .submission
                .submitted_day()
                .checked_add(self.submission.policy().roadshow_days())
                .ok_or_else(|| {
                    IpoError::new(
                        IpoErrorCodeV1::ArithmeticOverflow,
                        "candidate deadline overflow",
                    )
                })?;
            if game_day > deadline {
                self.status = IpoApplicationStatusV1::Expired;
                return Ok(IpoExpiryResultV1 {
                    expired: true,
                    status: self.status,
                });
            }
        } else if self.status == IpoApplicationStatusV1::Roadshow {
            let end_day = self
                .roadshow
                .as_ref()
                .ok_or_else(|| {
                    IpoError::new(
                        IpoErrorCodeV1::CorruptedSnapshot,
                        "roadshow application is missing its roadshow",
                    )
                })?
                .end_day();
            if game_day > end_day {
                self.status = IpoApplicationStatusV1::Expired;
                return Ok(IpoExpiryResultV1 {
                    expired: true,
                    status: self.status,
                });
            }
        }
        Ok(IpoExpiryResultV1 {
            expired: false,
            status: self.status,
        })
    }

    fn compute_hash(&self) -> Result<String, IpoError> {
        let mut writer = new_writer(APPLICATION_HASH_DOMAIN)?;
        hash_text(&mut writer, self.submission.submission_hash())?;
        hash_text(&mut writer, self.status.persisted_name())?;
        hash_optional_text(
            &mut writer,
            "roadshowHash",
            self.roadshow.as_ref().map(IpoRoadshowV1::roadshow_hash),
        )?;
        hash_optional_text(
            &mut writer,
            "listingPlanHash",
            self.listing_plan.as_ref().map(IpoListingPlanV1::plan_hash),
        )?;
        hash_optional_long(&mut writer, "listingDay", self.listing_day)?;
        writer
            .optional_signed_long(
                "listingAppliedAmountMinorUnits",
                self.listing_applied_amount.map(Money::minor_units),
            )
            .map_err(canonical_error)?;
        hash_optional_text(
            &mut writer,
            "escrowHash",
            self.escrow.as_ref().map(IpoEscrowScheduleV1::schedule_hash),
        )?;
        hash_optional_text(
            &mut writer,
            "cancellationHash",
            self.cancellation
                .as_ref()
                .map(IpoCancellationV1::cancellation_hash),
        )?;
        hash_long(&mut writer, self.last_game_day, "lastGameDay")?;
        Ok(writer.finish_hex())
    }
}

/// 纯领域 IPO 恢复快照。
///
/// 字段保持不透明，调用方只能通过 `PlayerIpoApplicationV1::snapshot` 和 `restore` 往返；
/// 后续 StateStore owner part 负责把该值编码到同代 `corporate` 子载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoApplicationSnapshotV1 {
    submission: IpoApplicationSubmissionV1,
    status: IpoApplicationStatusV1,
    roadshow: Option<IpoRoadshowV1>,
    listing_plan: Option<IpoListingPlanV1>,
    listing_day: Option<u64>,
    listing_applied_amount: Option<Money>,
    escrow: Option<IpoEscrowScheduleV1>,
    cancellation: Option<IpoCancellationV1>,
    last_game_day: u64,
    state_hash: String,
}

impl IpoApplicationSnapshotV1 {
    /// 返回快照中的申请身份。
    #[must_use]
    pub fn application_id(&self) -> &str {
        self.submission.application_id()
    }

    /// 返回快照中的生命周期。
    #[must_use]
    pub const fn status(&self) -> IpoApplicationStatusV1 {
        self.status
    }

    /// 返回快照规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 一次性申请提交结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoSubmissionResultV1 {
    status: IpoTransitionStatusV1,
    application_id: String,
    submission_hash: String,
}

impl IpoSubmissionResultV1 {
    /// 返回提交转换状态。
    #[must_use]
    pub const fn status(&self) -> IpoTransitionStatusV1 {
        self.status
    }

    /// 返回申请身份。
    #[must_use]
    pub fn application_id(&self) -> &str {
        &self.application_id
    }

    /// 返回规范申请哈希。
    #[must_use]
    pub fn submission_hash(&self) -> &str {
        &self.submission_hash
    }
}

/// 一次性玩家 IPO 候选登记簿。
///
/// 同一玩家公司只允许一个活动候选；取消或到期后可创建新的申请。任何一次成功挂牌都会永久
/// 阻止同一玩家公司再次提交，以确保当前 Stage 5 只能发生一次 IPO。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoApplicationBookV1 {
    applications: BTreeMap<String, PlayerIpoApplicationV1>,
}

impl IpoApplicationBookV1 {
    /// 创建空登记簿。
    #[must_use]
    pub fn empty() -> Self {
        Self {
            applications: BTreeMap::new(),
        }
    }

    /// 提交一次性申请；同身份同载荷重放，不同活动候选或已挂牌历史会失败。
    pub fn submit(
        &mut self,
        submission: IpoApplicationSubmissionV1,
    ) -> Result<IpoSubmissionResultV1, IpoError> {
        if let Some(existing) = self.applications.get(submission.application_id()) {
            if existing.submission.submission_hash() == submission.submission_hash() {
                return Ok(IpoSubmissionResultV1 {
                    status: IpoTransitionStatusV1::Replayed,
                    application_id: submission.application_id().to_owned(),
                    submission_hash: submission.submission_hash().to_owned(),
                });
            }
            return Err(IpoError::new(
                IpoErrorCodeV1::RequestConflict,
                "IPO application identity conflicts with an existing application",
            ));
        }
        let requested_issuer_key = issuer_key(submission.player_id(), submission.company_id());
        for existing in self.applications.values() {
            if issuer_key(
                existing.submission.player_id(),
                existing.submission.company_id(),
            ) != requested_issuer_key
            {
                continue;
            }
            if existing.status == IpoApplicationStatusV1::Listed {
                return Err(IpoError::new(
                    IpoErrorCodeV1::AlreadyIssued,
                    "player company has already completed its one-time IPO",
                ));
            }
            if matches!(
                existing.status,
                IpoApplicationStatusV1::Candidate
                    | IpoApplicationStatusV1::Roadshow
                    | IpoApplicationStatusV1::ListingPrepared
            ) {
                return Err(IpoError::new(
                    IpoErrorCodeV1::ActiveApplicationExists,
                    "player company already has an active IPO candidate",
                ));
            }
        }
        let application_id = submission.application_id().to_owned();
        let submission_hash = submission.submission_hash().to_owned();
        self.applications.insert(
            application_id.clone(),
            PlayerIpoApplicationV1::new(submission),
        );
        Ok(IpoSubmissionResultV1 {
            status: IpoTransitionStatusV1::Applied,
            application_id,
            submission_hash,
        })
    }

    /// 返回只读申请。
    #[must_use]
    pub fn application(&self, application_id: &str) -> Option<&PlayerIpoApplicationV1> {
        self.applications.get(application_id)
    }

    /// 返回可执行状态转换的申请；字段仍由领域方法保护。
    pub fn application_mut(&mut self, application_id: &str) -> Option<&mut PlayerIpoApplicationV1> {
        self.applications.get_mut(application_id)
    }

    /// 返回全部申请，按申请身份稳定排序。
    #[must_use]
    pub const fn applications(&self) -> &BTreeMap<String, PlayerIpoApplicationV1> {
        &self.applications
    }

    /// 导出登记簿恢复快照。
    pub fn snapshot(&self) -> Result<IpoApplicationBookSnapshotV1, IpoError> {
        let applications = self
            .applications
            .values()
            .map(PlayerIpoApplicationV1::snapshot)
            .collect::<Result<Vec<_>, _>>()?;
        Ok(IpoApplicationBookSnapshotV1 {
            applications,
            state_hash: compute_book_hash(&self.applications)?,
        })
    }

    /// 恢复登记簿，并重新验证全部申请、一次性约束和登记簿哈希。
    pub fn restore(snapshot: IpoApplicationBookSnapshotV1) -> Result<Self, IpoError> {
        let mut applications = BTreeMap::new();
        for application_snapshot in snapshot.applications {
            let application = PlayerIpoApplicationV1::restore(application_snapshot)?;
            let application_id = application.submission.application_id().to_owned();
            if applications
                .insert(application_id.clone(), application)
                .is_some()
            {
                return Err(IpoError::new(
                    IpoErrorCodeV1::CorruptedSnapshot,
                    format!("duplicate IPO application id in book: {application_id}"),
                ));
            }
        }
        validate_book_issuer_constraints(&applications)?;
        let computed_hash = compute_book_hash(&applications)?;
        if computed_hash != snapshot.state_hash {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "IPO application book hash does not match snapshot payload",
            ));
        }
        Ok(Self { applications })
    }
}

/// 一次性 IPO 登记簿恢复快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoApplicationBookSnapshotV1 {
    applications: Vec<IpoApplicationSnapshotV1>,
    state_hash: String,
}

impl IpoApplicationBookSnapshotV1 {
    /// 返回快照中的申请数量。
    #[must_use]
    pub fn application_count(&self) -> usize {
        self.applications.len()
    }

    /// 返回登记簿规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// IPO 领域稳定错误分类。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum IpoErrorCodeV1 {
    /// 输入身份、日期或字段结构非法。
    InvalidInput,
    /// 请求了未发布或并非精确匹配的 IPO 政策。
    UnsupportedPolicy,
    /// 披露结构不满足当前合同。
    InvalidDisclosure,
    /// 资产数量、经营历史、收入、利润或覆盖率不足。
    InsufficientAssets,
    /// 价格、股数或分配不合法。
    InvalidPricing,
    /// 公众流通比例不在允许区间，或取整后突破控制权上限。
    InvalidFloatRatio,
    /// 定价日不满足 30 日路演边界。
    RoadshowNotComplete,
    /// 定价绑定了不同披露。
    DisclosureMismatch,
    /// 受检算术溢出或超出有符号 64 位整数范围。
    ArithmeticOverflow,
    /// 现金意图金额或身份不合法。
    InvalidIntent,
    /// 托管金额或批次结构不合法。
    InvalidEscrow,
    /// 应用层提供的解禁证据结构不合法。
    InvalidUnlockEvidence,
    /// 游戏日发生倒退。
    DateRegression,
    /// 日期早于其业务前置日。
    InvalidDate,
    /// 当前生命周期不允许该转换。
    InvalidState,
    /// 同一身份已经绑定了不同载荷。
    RequestConflict,
    /// 候选已经到期。
    ApplicationExpired,
    /// 同一玩家公司已经完成一次性 IPO。
    AlreadyIssued,
    /// 同一玩家公司已有活动候选。
    ActiveApplicationExists,
    /// 恢复载荷的结构、哈希或状态组合损坏。
    CorruptedSnapshot,
}

impl IpoErrorCodeV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::InvalidInput => "INVALID_INPUT",
            Self::UnsupportedPolicy => "UNSUPPORTED_POLICY",
            Self::InvalidDisclosure => "INVALID_DISCLOSURE",
            Self::InsufficientAssets => "INSUFFICIENT_ASSETS",
            Self::InvalidPricing => "INVALID_PRICING",
            Self::InvalidFloatRatio => "INVALID_FLOAT_RATIO",
            Self::RoadshowNotComplete => "ROADSHOW_NOT_COMPLETE",
            Self::DisclosureMismatch => "DISCLOSURE_MISMATCH",
            Self::ArithmeticOverflow => "ARITHMETIC_OVERFLOW",
            Self::InvalidIntent => "INVALID_INTENT",
            Self::InvalidEscrow => "INVALID_ESCROW",
            Self::InvalidUnlockEvidence => "INVALID_UNLOCK_EVIDENCE",
            Self::DateRegression => "DATE_REGRESSION",
            Self::InvalidDate => "INVALID_DATE",
            Self::InvalidState => "INVALID_STATE",
            Self::RequestConflict => "REQUEST_CONFLICT",
            Self::ApplicationExpired => "APPLICATION_EXPIRED",
            Self::AlreadyIssued => "ALREADY_ISSUED",
            Self::ActiveApplicationExists => "ACTIVE_APPLICATION_EXISTS",
            Self::CorruptedSnapshot => "CORRUPTED_SNAPSHOT",
        }
    }
}

/// IPO 领域错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IpoError {
    code: IpoErrorCodeV1,
    diagnostic: String,
}

impl IpoError {
    fn new(code: IpoErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误分类。
    #[must_use]
    pub const fn code(&self) -> IpoErrorCodeV1 {
        self.code
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for IpoError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(
            formatter,
            "{}: {}",
            self.code.persisted_name(),
            self.diagnostic
        )
    }
}

impl std::error::Error for IpoError {}

fn validate_submission(submission: &IpoApplicationSubmissionV1) -> Result<(), IpoError> {
    if submission.compute_hash()? != submission.submission_hash {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "submission hash does not match snapshot payload",
        ));
    }
    if submission.disclosure.compute_hash()? != submission.disclosure.disclosure_hash {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "disclosure hash does not match snapshot payload",
        ));
    }
    if submission.policy != IpoPolicyV1::stage5_v1() {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "submission policy differs from the current IPO policy",
        ));
    }
    Ok(())
}

fn validate_snapshot_shape(snapshot: &IpoApplicationSnapshotV1) -> Result<(), IpoError> {
    if snapshot.last_game_day < snapshot.submission.submitted_day() {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "snapshot last day predates submission",
        ));
    }
    let invalid = match snapshot.status {
        IpoApplicationStatusV1::Candidate => {
            snapshot.roadshow.is_some()
                || snapshot.listing_plan.is_some()
                || snapshot.listing_day.is_some()
                || snapshot.listing_applied_amount.is_some()
                || snapshot.escrow.is_some()
                || snapshot.cancellation.is_some()
        }
        IpoApplicationStatusV1::Roadshow => {
            snapshot.roadshow.is_none()
                || snapshot.listing_plan.is_some()
                || snapshot.listing_day.is_some()
                || snapshot.listing_applied_amount.is_some()
                || snapshot.escrow.is_some()
                || snapshot.cancellation.is_some()
        }
        IpoApplicationStatusV1::ListingPrepared => {
            snapshot.roadshow.is_none()
                || snapshot.listing_plan.is_none()
                || snapshot.listing_day.is_some()
                || snapshot.listing_applied_amount.is_some()
                || snapshot.escrow.is_some()
                || snapshot.cancellation.is_some()
        }
        IpoApplicationStatusV1::Listed => {
            snapshot.roadshow.is_none()
                || snapshot.listing_plan.is_none()
                || snapshot.listing_day.is_none()
                || snapshot.listing_applied_amount.is_none()
                || snapshot.escrow.is_none()
                || snapshot.cancellation.is_some()
        }
        IpoApplicationStatusV1::Cancelled => {
            snapshot.cancellation.is_none()
                || snapshot.listing_day.is_some()
                || snapshot.listing_applied_amount.is_some()
                || snapshot.escrow.is_some()
        }
        IpoApplicationStatusV1::Expired => {
            snapshot.listing_plan.is_some()
                || snapshot.listing_day.is_some()
                || snapshot.listing_applied_amount.is_some()
                || snapshot.escrow.is_some()
                || snapshot.cancellation.is_some()
        }
    };
    if invalid {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "snapshot lifecycle fields are inconsistent",
        ));
    }
    if let Some(roadshow) = &snapshot.roadshow {
        let may_be_before_roadshow_end = matches!(
            snapshot.status,
            IpoApplicationStatusV1::Roadshow | IpoApplicationStatusV1::Cancelled
        );
        if roadshow.start_day < snapshot.submission.submitted_day()
            || roadshow.end_day < roadshow.start_day
            || (!may_be_before_roadshow_end && roadshow.end_day > snapshot.last_game_day)
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "snapshot roadshow day ordering is invalid",
            ));
        }
    }
    if let Some(listing_day) = snapshot.listing_day {
        let plan = snapshot.listing_plan.as_ref().ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "snapshot listing day is missing its plan",
            )
        })?;
        if listing_day < plan.pricing().price_day() || listing_day > snapshot.last_game_day {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "snapshot listing day is invalid",
            ));
        }
        if snapshot.listing_applied_amount != Some(plan.founder_immediate_intent().amount()) {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "snapshot listing amount differs from the founder intent",
            ));
        }
    }
    Ok(())
}

fn pricing_input_matches_plan(input: &IpoPricingInputV1, plan: &IpoListingPlanV1) -> bool {
    input.price_day == plan.pricing().price_day()
        && input.disclosure_id == plan.pricing().disclosure_id()
        && input.disclosure_hash == plan.pricing().disclosure_hash()
        && input.approved_fair_price_per_share == plan.pricing().approved_fair_price_per_share()
        && input.total_shares == plan.pricing().total_shares()
        && input.float_ppm == plan.pricing().float_ppm()
}

fn unlock_blockers(
    plan: &IpoListingPlanV1,
    disclosure: &IpoDisclosureV1,
    evidence: &IpoUnlockEvidenceV1,
) -> BTreeSet<IpoUnlockBlockerV1> {
    let mut blockers = BTreeSet::new();
    if evidence.disclosure_id() != disclosure.disclosure_id()
        || evidence.disclosure_hash() != disclosure.disclosure_hash()
        || plan.pricing().disclosure_id() != disclosure.disclosure_id()
        || plan.pricing().disclosure_hash() != disclosure.disclosure_hash()
    {
        blockers.insert(IpoUnlockBlockerV1::DisclosureMismatch);
    }
    if evidence.asset_basis_hash() != disclosure.asset_basis_hash() {
        blockers.insert(IpoUnlockBlockerV1::AssetBasisMismatch);
    }
    if evidence.material_events_open() {
        blockers.insert(IpoUnlockBlockerV1::MaterialEventsOpen);
    }
    if evidence.asset_coverage().ppm() < plan.policy().minimum_asset_coverage_ppm() {
        blockers.insert(IpoUnlockBlockerV1::AssetCoverageBelowThreshold);
    }
    if !evidence.obligations_clear() {
        blockers.insert(IpoUnlockBlockerV1::OutstandingObligations);
    }
    if evidence.open_claim_count() > 0 {
        blockers.insert(IpoUnlockBlockerV1::OpenClaims);
    }
    if evidence.buyback_reserved() {
        blockers.insert(IpoUnlockBlockerV1::BuybackReserved);
    }
    blockers
}

fn issuer_key(player_id: &str, company_id: &str) -> (String, String) {
    (player_id.to_owned(), company_id.to_owned())
}

fn validate_book_issuer_constraints(
    applications: &BTreeMap<String, PlayerIpoApplicationV1>,
) -> Result<(), IpoError> {
    let mut listed = BTreeSet::new();
    let mut active = BTreeSet::new();
    for application in applications.values() {
        let key = issuer_key(
            application.submission.player_id(),
            application.submission.company_id(),
        );
        if application.status == IpoApplicationStatusV1::Listed && !listed.insert(key.clone()) {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "IPO book contains more than one listed application for an issuer",
            ));
        }
        if matches!(
            application.status,
            IpoApplicationStatusV1::Candidate
                | IpoApplicationStatusV1::Roadshow
                | IpoApplicationStatusV1::ListingPrepared
        ) && !active.insert(key.clone())
        {
            return Err(IpoError::new(
                IpoErrorCodeV1::CorruptedSnapshot,
                "IPO book contains multiple active applications for an issuer",
            ));
        }
    }
    if !listed.is_disjoint(&active) {
        return Err(IpoError::new(
            IpoErrorCodeV1::CorruptedSnapshot,
            "IPO book contains an active application after a listed IPO",
        ));
    }
    Ok(())
}

fn compute_book_hash(
    applications: &BTreeMap<String, PlayerIpoApplicationV1>,
) -> Result<String, IpoError> {
    let mut writer = new_writer(BOOK_HASH_DOMAIN)?;
    for (application_id, application) in applications {
        hash_text(&mut writer, application_id)?;
        hash_text(&mut writer, &application.compute_hash()?)?;
    }
    Ok(writer.finish_hex())
}

fn new_writer(domain: &str) -> Result<CanonicalWriter, IpoError> {
    CanonicalWriter::new(domain).map_err(canonical_error)
}

fn canonical_error(error: sxb_canonical::CanonicalError) -> IpoError {
    IpoError::new(
        IpoErrorCodeV1::InvalidInput,
        format!("canonical encoding failed: {error}"),
    )
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), IpoError> {
    writer.text(value).map_err(canonical_error)
}

fn hash_long(writer: &mut CanonicalWriter, value: u64, label: &str) -> Result<(), IpoError> {
    writer
        .signed_long(
            label,
            i64::try_from(value).map_err(|_| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    format!("{label} exceeds Java signed long"),
                )
            })?,
        )
        .map_err(canonical_error)
}

fn hash_optional_long(
    writer: &mut CanonicalWriter,
    label: &str,
    value: Option<u64>,
) -> Result<(), IpoError> {
    let value = value
        .map(|current| {
            i64::try_from(current).map_err(|_| {
                IpoError::new(
                    IpoErrorCodeV1::ArithmeticOverflow,
                    format!("{label} exceeds Java signed long"),
                )
            })
        })
        .transpose()?;
    writer
        .optional_signed_long(label, value)
        .map_err(canonical_error)
}

fn hash_optional_text(
    writer: &mut CanonicalWriter,
    label: &str,
    value: Option<&str>,
) -> Result<(), IpoError> {
    writer.optional_text(label, value).map_err(canonical_error)
}

fn hash_money(writer: &mut CanonicalWriter, label: &str, value: Money) -> Result<(), IpoError> {
    writer
        .signed_long(label, value.minor_units())
        .map_err(canonical_error)
}

fn hash_bool(writer: &mut CanonicalWriter, label: &str, value: bool) -> Result<(), IpoError> {
    writer
        .unsigned_int(label, u32::from(value))
        .map_err(canonical_error)
}

fn stable_id(prefix: &str, values: &[&str], domain: &str) -> Result<String, IpoError> {
    let mut writer = new_writer(domain)?;
    for value in values {
        hash_text(&mut writer, value)?;
    }
    let hash = writer.finish_hex();
    let short = hash.get(..32).ok_or_else(|| {
        IpoError::new(
            IpoErrorCodeV1::InvalidInput,
            "canonical hash is shorter than a stable id suffix",
        )
    })?;
    Ok(format!("{prefix}-{short}"))
}

fn cash_intent_claim_name(kind: IpoCashIntentKindV1) -> &'static str {
    match kind {
        IpoCashIntentKindV1::FounderImmediate => "FOUNDER_IMMEDIATE",
        IpoCashIntentKindV1::Tranche90 => "T90",
        IpoCashIntentKindV1::Tranche180 => "T180",
    }
}

fn tranche_claim_name(kind: IpoTrancheKindV1) -> &'static str {
    kind.persisted_name()
}

fn require_identifier(value: String, label: &str, maximum: usize) -> Result<String, IpoError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(IpoError::new(
            IpoErrorCodeV1::InvalidInput,
            format!("{label} must be bounded visible ASCII without spaces"),
        ));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, IpoError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(IpoError::new(
            IpoErrorCodeV1::InvalidInput,
            format!("{label} must be a lower-case SHA-256 hash"),
        ));
    }
    Ok(value)
}

fn require_java_long(value: u64, label: &str) -> Result<(), IpoError> {
    if value > i64::MAX as u64 {
        return Err(IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} exceeds Java signed long"),
        ));
    }
    Ok(())
}

fn require_java_int(value: u32, label: &str) -> Result<(), IpoError> {
    if value > i32::MAX as u32 {
        return Err(IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} exceeds Java signed int"),
        ));
    }
    Ok(())
}

fn apply_ppm_floor(value: i64, ppm: i128, label: &str) -> Result<i64, IpoError> {
    let product = i128::from(value).checked_mul(ppm).ok_or_else(|| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} multiplication overflow"),
        )
    })?;
    let result = product / RATE_PPM_DENOMINATOR;
    i64::try_from(result).map_err(|_| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} exceeds Java signed long"),
        )
    })
}

fn apply_ppm_ceil(value: i64, ppm: i128, label: &str) -> Result<i64, IpoError> {
    let floor = apply_ppm_floor(value, ppm, label)?;
    let product = i128::from(value).checked_mul(ppm).ok_or_else(|| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} multiplication overflow"),
        )
    })?;
    let remainder = product % RATE_PPM_DENOMINATOR;
    if remainder == 0 {
        return Ok(floor);
    }
    floor.checked_add(1).ok_or_else(|| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} ceiling overflow"),
        )
    })
}

fn apply_ppm_round_half_up(value: i64, ppm: i128, label: &str) -> Result<i64, IpoError> {
    if value < 0 || ppm < 0 {
        return Err(IpoError::new(
            IpoErrorCodeV1::InvalidInput,
            format!("{label} requires non-negative inputs"),
        ));
    }
    let product = i128::from(value).checked_mul(ppm).ok_or_else(|| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} multiplication overflow"),
        )
    })?;
    let half = RATE_PPM_DENOMINATOR / 2;
    let rounded = product.checked_add(half).ok_or_else(|| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} rounding overflow"),
        )
    })? / RATE_PPM_DENOMINATOR;
    i64::try_from(rounded).map_err(|_| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} exceeds Java signed long"),
        )
    })
}

fn round_half_up_u64(
    value: u64,
    numerator: u64,
    denominator: u64,
    label: &str,
) -> Result<u64, IpoError> {
    if denominator == 0 {
        return Err(IpoError::new(
            IpoErrorCodeV1::InvalidInput,
            format!("{label} denominator cannot be zero"),
        ));
    }
    let product = u128::from(value)
        .checked_mul(u128::from(numerator))
        .ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::ArithmeticOverflow,
                format!("{label} multiplication overflow"),
            )
        })?;
    let denominator = u128::from(denominator);
    let rounded = product
        .checked_add(denominator.checked_div(2).ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::ArithmeticOverflow,
                format!("{label} rounding denominator is zero"),
            )
        })?)
        .ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::ArithmeticOverflow,
                format!("{label} rounding overflow"),
            )
        })?
        .checked_div(denominator)
        .ok_or_else(|| {
            IpoError::new(
                IpoErrorCodeV1::ArithmeticOverflow,
                format!("{label} rounding denominator is zero"),
            )
        })?;
    u64::try_from(rounded).map_err(|_| {
        IpoError::new(
            IpoErrorCodeV1::ArithmeticOverflow,
            format!("{label} exceeds Java signed long"),
        )
    })
}

fn invalid_transition(status: IpoApplicationStatusV1, action: &str) -> IpoError {
    IpoError::new(
        IpoErrorCodeV1::InvalidState,
        format!("cannot {action} from IPO state {}", status.persisted_name()),
    )
}

fn invalid_tranche_transition(status: IpoTrancheStatusV1, action: &str) -> IpoError {
    IpoError::new(
        IpoErrorCodeV1::InvalidState,
        format!(
            "cannot {action} from tranche state {}",
            status.persisted_name()
        ),
    )
}

#[path = "ipo/ipo_codec.rs"]
pub(crate) mod ipo_codec;
